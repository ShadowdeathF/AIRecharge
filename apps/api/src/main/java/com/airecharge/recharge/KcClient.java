package com.airecharge.recharge;

import static com.airecharge.recharge.FulfillmentCatalog.bad;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.*;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Server-to-server client. Setup is optional until KC redemption is enabled. */
@Component
public class KcClient {
    private static final Set<String> REDEMPTION_STATES = Set.of(
            "awaiting_authorization", "authorization_expired", "authorization_rejected",
            "pending", "fulfilled", "failed");
    private static final Set<String> PROGRESS_STAGES = Set.of(
            "order_created", "account_checked", "payment_prepared", "upstream_order_created",
            "payment_succeeded", "payment_failed", "subscription_confirmed", "subscription_failed");
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final SecureRandom random = new SecureRandom();
    private final String merchant, keyId;
    private final URI base;
    private final PrivateKey key;

    public KcClient(ObjectMapper json, @Value("${KC_REDEMPTION_ENABLED:false}") boolean enabled,
            @Value("${KC_BASE_URL:}") String address, @Value("${KC_MERCHANT_ID:}") String merchant,
            @Value("${KC_SIGNING_KEY_ID:}") String keyId, @Value("${KC_SIGNING_KEY_FILE:}") String keyFile)
            throws IOException, GeneralSecurityException {
        this.json = json;
        this.merchant = merchant;
        this.keyId = keyId;
        if (!enabled) { base = null; key = null; return; }
        base = URI.create(address);
        boolean local = "http".equals(base.getScheme()) && "127.0.0.1".equals(base.getHost());
        if ((!local && !"https".equals(base.getScheme())) || base.getHost() == null
                || base.getUserInfo() != null || base.getQuery() != null || base.getFragment() != null
                || !Set.of("", "/").contains(base.getPath()) || !validId(merchant) || !validId(keyId))
            throw new IllegalArgumentException("Invalid KC server or signing configuration");
        String pem = Files.readString(Path.of(keyFile)).trim();
        if (!pem.startsWith("-----BEGIN PRIVATE KEY-----") || !pem.endsWith("-----END PRIVATE KEY-----"))
            throw new IllegalArgumentException("KC requires a PKCS8 signing key");
        byte[] der = Base64.getDecoder().decode(pem.substring(27, pem.length()-25).replaceAll("\\s", ""));
        try { key = KeyFactory.getInstance("Ed25519").generatePrivate(new PKCS8EncodedKeySpec(der)); }
        finally { Arrays.fill(der, (byte)0); }
    }

    private static boolean validId(String value) {
        return value != null && value.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,63}");
    }

    public String redeem(String code, UUID unit) {
        String plan = call("/v1/codes/validate", Map.of("code", code)).path("plan").asText();
        if (!validId(plan)) throw bad("KC 未返回有效套餐");
        return status(call("/v1/redemptions", Map.of("code", code, "plan", plan, "clientOrder", unit.toString())), unit);
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RedemptionResult(String status,
            @JsonProperty("finishedAt") String finishedAt,
            @JsonProperty("fulfillmentMode") String fulfillmentMode,
            @JsonProperty("testSubscriptionOrder") String testSubscriptionOrder,
            List<ProgressEvent> progress) {}

    public record ProgressEvent(String stage, String at) {}

    public String result(UUID unit) {
        return receipt(unit).status();
    }

    public RedemptionResult receipt(UUID unit) {
        JsonNode data = call("/v1/redemptions/result", Map.of("clientOrder", unit.toString()));
        if (data == null) return new RedemptionResult("not_started", null, null, null, null);
        String state = status(data, unit);
        List<ProgressEvent> progress = progressEvents(data.path("progress"), state);
        String mode = "test".equals(data.path("fulfillmentMode").textValue()) ? "test" : null;
        if (!"fulfilled".equals(state) && !"failed".equals(state)) {
            return new RedemptionResult(state, null, "pending".equals(state) && progress != null ? mode : null, null, progress);
        }
        String order = data.path("testSubscriptionOrder").textValue();
        if (mode == null || order == null || !order.matches("SIM-SUB-[A-F0-9]{16}")) order = null;
        if ("failed".equals(state) && order == null) return new RedemptionResult(state, null, null, null, progress);
        return new RedemptionResult(state, utcTimestamp(data.path("finishedAt").textValue()), mode, order, progress);
    }

    private static List<ProgressEvent> progressEvents(JsonNode events, String state) {
        if (!events.isArray()) return null;
        List<ProgressEvent> progress = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (JsonNode event : events) {
            String stage = event.path("stage").textValue();
            if (stage == null || !PROGRESS_STAGES.contains(stage)) continue;
            if ("subscription_confirmed".equals(stage) && !"fulfilled".equals(state)) continue;
            if ("subscription_failed".equals(stage) && !"failed".equals(state)) continue;
            String at = utcTimestamp(event.path("at").textValue());
            if (at != null && seen.add(stage)) progress.add(new ProgressEvent(stage, at));
        }
        if (seen.contains("payment_succeeded") && seen.contains("payment_failed")) return null;
        return progress.isEmpty() ? null : List.copyOf(progress);
    }

    private static String utcTimestamp(String value) {
        if (value == null || !value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\\.[0-9]{1,9})?Z")) return null;
        try {
            Instant.parse(value);
            return value;
        } catch (DateTimeParseException invalidDate) {
            return null;
        }
    }

    public String authorization(UUID unit) {
        JsonNode data = call("/v1/redemptions/authorization", Map.of("clientOrder", unit.toString()));
        status(data, unit);
        URI url = URI.create(data.path("authorizationUrl").asText());
        boolean local = "http".equals(url.getScheme()) && "127.0.0.1".equals(url.getHost());
        if ((!local && !"https".equals(url.getScheme())) || url.getHost() == null || url.getUserInfo() != null
                || url.getQuery() != null || url.getFragment() == null || !url.getFragment().matches("[A-Za-z0-9_-]{43}"))
            throw bad("履约方授权地址无效");
        return url.toASCIIString();
    }

    private String status(JsonNode data, UUID unit) {
        String state=data.path("status").asText();
        if (!unit.toString().equals(data.path("clientOrder").asText()) || !REDEMPTION_STATES.contains(state))
            throw bad("KC 结果待核实，请查询原订单");
        return state;
    }

    private JsonNode call(String path, Map<String,String> payload) {
        if (key == null) throw bad("商城尚未启用 KC 兑换");
        try {
            byte[] raw=json.writeValueAsBytes(payload);
            String timestamp=Long.toString(Instant.now().getEpochSecond());
            byte[] entropy=new byte[16]; random.nextBytes(entropy);
            var b64=Base64.getUrlEncoder().withoutPadding();
            String nonce=b64.encodeToString(entropy);
            String digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw));
            String canonical=String.join("\n","KC-MIDDLEWARE-REQUEST-V1",merchant,keyId,"POST",path,timestamp,nonce,digest);
            Signature signer=Signature.getInstance("Ed25519");
            signer.initSign(key);
            signer.update(canonical.getBytes(StandardCharsets.UTF_8));
            var request=HttpRequest.newBuilder(base.resolve(path)).timeout(Duration.ofSeconds(8))
                    .header("Content-Type","application/json").header("X-KC-Principal",merchant)
                    .header("X-KC-Key-Id",keyId).header("X-KC-Timestamp",timestamp).header("X-KC-Nonce",nonce)
                    .header("X-KC-Signature",b64.encodeToString(signer.sign())).POST(HttpRequest.BodyPublishers.ofByteArray(raw)).build();
            var response = sendBounded(http, request);
            JsonNode data = json.readTree(response.body());
            if (response.statusCode() == 503 && data != null && "authorization_unavailable".equals(data.path("error").asText()))
                throw bad("履约方尚未配置账号授权入口，请稍后重试");
            if (response.statusCode() == 404 && path.equals("/v1/redemptions/result") && data != null
                    && "not_found".equals(data.path("error").asText())) return null;
            if (response.statusCode() != 200) throw bad("KC 请求未确认，请保留原订单查询");
            if (data == null || !data.isObject()) throw bad("KC 响应无效");
            return data;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw bad("KC 请求已中断，请查询原订单");
        } catch (IOException | GeneralSecurityException | ExecutionException | TimeoutException e) {
            throw bad("KC 暂时不可用，请查询原订单");
        }
    }

    static HttpResponse<byte[]> sendBounded(HttpClient client, HttpRequest request)
            throws InterruptedException, ExecutionException, TimeoutException {
        Duration timeout = request.timeout().orElseThrow();
        var exchange = client.sendAsync(request, info -> new BoundedBody());
        try {
            return exchange.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
        } finally {
            if (!exchange.isDone()) exchange.cancel(true);
        }
    }

    private static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> body = HttpResponse.BodySubscribers.ofByteArray();
        private Flow.Subscription upstream;
        private int remaining = 4096;

        @Override public CompletionStage<byte[]> getBody() { return body.getBody(); }
        @Override public void onSubscribe(Flow.Subscription subscription) {
            upstream = subscription;
            body.onSubscribe(subscription);
        }
        @Override public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) {
                if (buffer.remaining() > remaining) {
                    upstream.cancel();
                    body.onError(new IOException("KC response exceeds the byte limit"));
                    return;
                }
                remaining -= buffer.remaining();
            }
            body.onNext(buffers);
        }
        @Override public void onError(Throwable failure) { body.onError(failure); }
        @Override public void onComplete() { body.onComplete(); }
    }
}
