package com.airecharge.recharge;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

class AiClubReadAdapterTests {
    private final HttpClient transport = mock(HttpClient.class);
    private final AiClubRechargeProvider adapter =
            new AiClubRechargeProvider(new ObjectMapper(), "test-only", transport);
    private final RechargeProvider.Context ctx =
            new RechargeProvider.Context(UUID.randomUUID().toString(), "TEST-ONLY", "plus", 30);

    @SuppressWarnings("unchecked")
    private void replies(int status, String body, Map<String, List<String>> headers)
            throws Exception {
        HttpResponse<byte[]> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(body.getBytes(StandardCharsets.UTF_8));
        when(response.headers()).thenReturn(HttpHeaders.of(headers, (k, v) -> true));
        when(transport.send(
                        any(),
                        org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<byte[]>>any()))
                .thenReturn(response);
    }

    @Test
    void validateUsesFixedReadOnlyEndpointAndDoesNotForwardCredentials() throws Exception {
        replies(
                200,
                "{\"data\":{\"can_redeem\":true}}",
                Map.of("X-Request-ID", List.of("PR-test")));
        var validated = adapter.validate(ctx);
        assertTrue(validated.eligible());
        assertEquals("PR-test", validated.requestId());
        var request = ArgumentCaptor.forClass(HttpRequest.class);
        verify(transport).send(request.capture(), any());
        assertEquals(
                "https://cdk.ai-club.win/api/open/v1/subscriptions/validate",
                request.getValue().uri().toString());
        assertEquals("POST", request.getValue().method());
        assertEquals(
                "Bearer test-only",
                request.getValue().headers().firstValue("Authorization").orElseThrow());
        assertThrows(com.airecharge.exception.BusinessException.class, () -> adapter.preflight(ctx));
        assertThrows(
                com.airecharge.exception.BusinessException.class,
                () -> adapter.redeem(ctx, "unused"));
        verifyNoMoreInteractions(transport);
    }

    @Test
    void resultTokenQueryPreservesDocumentedVerificationExpiryAndSafeLink() throws Exception {
        replies(
                200,
                """
{"data":{"status":"verifying","verification":{"status":"active","url":"https://cdk.ai-club.win/verify/example",
        "expires_at":"2099-01-01T00:00:00Z"}}}
""",
                Map.of());
        var result = adapter.result(ctx, "test-token");
        assertEquals("VERIFYING", result.taskState());
        assertEquals("https://cdk.ai-club.win/verify/example", result.verificationUrl());
        assertNotNull(result.verificationExpires());
    }

    @Test
    void rejectReorderedOrIncompleteBatchAndHonorLimit() throws Exception {
        replies(
                200,
                "{\"data\":{\"items\":[{\"code\":\"other\",\"status\":\"unused\",\"can_redeem\":true}]}}",
                Map.of());
        assertThrows(RechargeProvider.Failure.class, () -> adapter.batch(List.of(ctx.card()), 10));
        replies(
                429,
                "",
                Map.of("Retry-After", List.of("127"), "X-Request-ID", List.of("PR-limit")));
        var limited = assertThrows(RechargeProvider.Failure.class, () -> adapter.lookup(ctx));
        assertEquals(127, limited.retryAfter);
        assertEquals("PR-limit", limited.requestId);
    }

    @Test
    void lookupReadsLatestResultOnlyAndFailsClosedOnUnknownIdentity() throws Exception {
        replies(
                200,
                "{\"data\":{\"latest_result\":{\"root_task_id\":\"123\",\"status\":\"completed\",\"payment_state\":\"paid\",\"entitlement_state\":\"active\"}}}",
                Map.of());
        var result = adapter.lookup(ctx);
        assertEquals("123", result.upstreamId());
        assertEquals("COMPLETED", result.taskState());
        replies(200, "{\"data\":{\"can_redeem\":true}}", Map.of());
        assertThrows(RechargeProvider.Failure.class, () -> adapter.lookup(ctx));
    }
}
