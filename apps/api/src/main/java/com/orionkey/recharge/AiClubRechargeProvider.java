package com.orionkey.recharge;

import com.fasterxml.jackson.databind.*;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;

@Component
public class AiClubRechargeProvider implements RechargeProvider {
    public static final String BASE = "https://cdk.ai-club.win/api/open/v1";
    private final ObjectMapper json;
    private final String apiKey;
    private final HttpClient http;

    @org.springframework.beans.factory.annotation.Autowired
    public AiClubRechargeProvider(ObjectMapper json, @Value("${AI_CLUB_API_KEY:}") String apiKey) {
        this(
                json,
                apiKey,
                HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(8))
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build());
    }

    AiClubRechargeProvider(ObjectMapper json, String apiKey, HttpClient http) {
        this.json = json;
        this.apiKey = apiKey;
        this.http = http;
    }

    public String code() {
        return "AI_CLUB";
    }

    public Validation validate(Context ctx) {
        var data =
                post("/subscriptions/validate", Map.of("code", ctx.card()), ctx.timeoutSeconds());
        return new Validation(
                data.path("can_redeem").isBoolean() && data.path("can_redeem").booleanValue(),
                ProviderResult.label(data, "reason_code"),
                ProviderResult.label(data, "request_id"));
    }

    public ProviderResult result(Context ctx, String token) {
        return ProviderResult.parse(
                post("/subscriptions/result", Map.of("result_token", token), ctx.timeoutSeconds()));
    }

    public ProviderResult lookup(Context ctx) {
        var data = post("/subscriptions/lookup", Map.of("code", ctx.card()), ctx.timeoutSeconds());
        var r = data.path("latest_result");
        if (!r.isObject())
            throw new Failure(
                    "no_matching_task", ProviderResult.label(data, "request_id"), 0, false);
        var result = (com.fasterxml.jackson.databind.node.ObjectNode) r;
        if (!result.has("request_id")) result.set("request_id", data.path("request_id"));
        return ProviderResult.parse(result);
    }

    public List<Stock> batch(List<String> cards, int timeout) {
        if (cards.isEmpty() || cards.size() > 50) throw FulfillmentCatalog.bad("每批允许 1 到 50 张卡");
        var items = post("/cdks/lookup-batch", Map.of("codes", cards), timeout).path("items");
        if (!items.isArray() || items.size() != cards.size())
            throw new Failure("invalid_response", null, 0, false);
        List<Stock> result = new ArrayList<>();
        for (int i = 0; i < cards.size(); i++) {
            var item = items.get(i);
            if (!cards.get(i).equals(item.path("code").asText()))
                throw new Failure("invalid_response", null, 0, false);
            String state = ProviderResult.state(item, "status");
            boolean available =
                    "subscription".equals(item.path("business_type").asText())
                            && "unused".equals(state)
                            && item.path("can_redeem").isBoolean()
                            && item.path("can_redeem").booleanValue();
            result.add(new Stock(state, available));
        }
        return result;
    }

    private JsonNode post(String path, Object body, int timeout) {
        if (apiKey.isBlank()) throw new Failure("api_key_missing", null, 0, false);
        try {
            byte[] payload = json.writeValueAsBytes(body);
            if (payload.length > (path.equals("/cdks/lookup-batch") ? 16384 : 65536))
                throw FulfillmentCatalog.bad("请求超过供应商大小限制，请缩小批次");
            var request =
                    HttpRequest.newBuilder(URI.create(BASE + path))
                            .timeout(Duration.ofSeconds(timeout))
                            .header("Authorization", "Bearer " + apiKey)
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofByteArray(payload))
                            .build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            String reqId =
                    response.headers()
                            .firstValue("X-Request-ID")
                            .filter(v -> v.matches("[A-Za-z0-9_-]{1,80}"))
                            .orElse(null);
            int status = response.statusCode();
            if (reqId == null && status >= 400 && response.body().length <= 262144) {
                try {
                    var error = json.readTree(response.body());
                    if (error != null) reqId = ProviderResult.label(error, "request_id");
                } catch (IOException ignored) {
                    /* An HTTP backoff is authoritative even without an error envelope. */
                }
            }
            if (status == 429) {
                long seconds =
                        response.headers()
                                .firstValue("Retry-After")
                                .map(
                                        v -> {
                                            try {
                                                return Math.min(
                                                        31536000L, Math.max(1, Long.parseLong(v)));
                                            } catch (NumberFormatException e) {
                                                return 60L;
                                            }
                                        })
                                .orElse(60L);
                throw new Failure("rate_limited", reqId, seconds, true);
            }
            if (status >= 500) throw new Failure("service_unavailable", reqId, 0, true);
            if (response.body().length > 262144)
                throw new Failure("invalid_response", reqId, 0, false);
            JsonNode envelope = json.readTree(response.body());
            if (envelope == null) throw new Failure("invalid_response", reqId, 0, false);
            if (reqId == null) reqId = ProviderResult.label(envelope, "request_id");
            if (status != 200 || !envelope.path("data").isObject()) {
                String reason = ProviderResult.label(envelope.path("error"), "code");
                throw new Failure(reason == null ? "invalid_response" : reason, reqId, 0, false);
            }
            var data = (com.fasterxml.jackson.databind.node.ObjectNode) envelope.get("data");
            if (!data.has("request_id") && reqId != null) data.put("request_id", reqId);
            return data;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Failure("interrupted", null, 0, true);
        } catch (IOException e) {
            throw new Failure("network_or_protocol_error", null, 0, true);
        }
    }
}
