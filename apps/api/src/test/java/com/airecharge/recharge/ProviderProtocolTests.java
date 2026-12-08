package com.airecharge.recharge;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;

class ProviderProtocolTests {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void paidAndCompletedStillWaitForEntitlement() throws Exception {
        var r =
                ProviderResult.parse(
                        mapper.readTree(
                                """
{"status":"completed","payment_state":"paid","entitlement_state":"pending","cdk_status":"used"}
"""));
        assertEquals("ENTITLEMENT_PENDING", r.taskState());
        assertFalse(r.releasable());
    }

    @Test
    void failedMustHavePositiveEvidenceBeforeRelease() throws Exception {
        assertFalse(result("failed", "unknown", "unused").releasable());
        assertFalse(result("failed", "unpaid", "processing").releasable());
        assertTrue(result("failed", "unpaid", "unused").releasable());
        assertFalse(result("completed", "unpaid", "unused").releasable());
    }

    @Test
    void pausedPollingAndUntrustedVerificationLinks() throws Exception {
        var r =
                ProviderResult.parse(
                        mapper.readTree(
                                """
{"status":"verifying","query_paused":true,"verification":{"status":"active",
"url":"https://cdk.ai-club.win.attacker.invalid/verify/demo","expires_at":"2099-01-01T00:00:00Z"}}
"""));
        assertEquals("MANUAL_REVIEW", r.taskState());
        assertNull(r.verificationUrl());
    }

    private ProviderResult result(String status, String payment, String stock) {
        return ProviderResult.parse(
                mapper.createObjectNode()
                        .put("status", status)
                        .put("payment_state", payment)
                        .put("cdk_status", stock));
    }
}
