package com.airecharge.service;

import com.airecharge.constant.ErrorCode;
import com.airecharge.exception.BusinessException;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.RSAKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

import static java.nio.charset.StandardCharsets.UTF_8;

@Component
public class AlipayGateway {
    public static final String PROVIDER = "native_alipay";
    private static final String PRODUCTION = "https://openapi.alipay.com/gateway.do";
    private static final String SANDBOX = "https://openapi-sandbox.dl.alipaydev.com/gateway.do";
    private static final String RESPONSE_FIELD = "alipay_trade_query_response";
    private static final int RESPONSE_LIMIT = 256 * 1024;
    private static final ZoneId ALIPAY_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final ObjectMapper json;
    private final String profileDir;
    private final boolean allowSandbox;
    private final RestClient http;

    public AlipayGateway(ObjectMapper json, @Value("${ALIPAY_PROFILE_DIR:}") String profileDir,
                         @Value("${ALIPAY_ALLOW_SANDBOX:false}") boolean allowSandbox) {
        this.json = json;
        this.profileDir = profileDir;
        this.allowSandbox = allowSandbox;
        var factory = new SimpleClientHttpRequestFactory() {
            @Override
            protected void prepareConnection(HttpURLConnection connection, String method) throws IOException {
                super.prepareConnection(connection, method);
                connection.setInstanceFollowRedirects(false);
            }
        };
        factory.setConnectTimeout(4000);
        factory.setReadTimeout(5000);
        http = RestClient.builder().requestFactory(factory).build();
    }

    public record Profile(String appId, String sellerId, String publicOrigin, String gateway,
                          boolean wapEnabled, PrivateKey merchantKey, PublicKey alipayKey) {}

    public Profile profile(String id) {
        try {
            if (profileDir.isBlank() || id == null || !id.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,63}"))
                throw new IllegalArgumentException();
            Path dir = Path.of(profileDir).resolve(id);
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) throw new IllegalArgumentException();
            JsonNode cfg = json.readTree(readSmall(dir.resolve("profile.json")));
            String appId = cfg.path("app_id").asText();
            String sellerId = cfg.path("seller_id").asText();
            if (!appId.matches("[0-9]{16}") || !sellerId.matches("[0-9]{16}")) throw new IllegalArgumentException();
            String gateway = switch (cfg.path("environment").asText("production")) {
                case "production" -> PRODUCTION;
                case "sandbox" -> {
                    if (!allowSandbox) throw new IllegalArgumentException();
                    yield SANDBOX;
                }
                default -> throw new IllegalArgumentException();
            };
            String origin = cfg.path("public_origin").asText().replaceFirst("/$", "");
            URI uri = URI.create(origin);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getRawUserInfo() != null
                    || !uri.getRawPath().isEmpty() || uri.getRawQuery() != null || uri.getRawFragment() != null)
                throw new IllegalArgumentException();
            KeyFactory rsa = KeyFactory.getInstance("RSA");
            var merchant = rsa.generatePrivate(new PKCS8EncodedKeySpec(pem(dir.resolve("merchant-private.pem"), "PRIVATE KEY")));
            var alipay = rsa.generatePublic(new X509EncodedKeySpec(pem(dir.resolve("alipay-public.pem"), "PUBLIC KEY")));
            if (((RSAKey) merchant).getModulus().bitLength() < 2048 || ((RSAKey) alipay).getModulus().bitLength() < 2048
                    || ((RSAKey) merchant).getModulus().equals(((RSAKey) alipay).getModulus()))
                throw new IllegalArgumentException();
            return new Profile(appId, sellerId, origin, gateway, cfg.path("wap_enabled").asBoolean(), merchant, alipay);
        } catch (IOException | GeneralSecurityException | RuntimeException invalid) {
            throw new BusinessException(ErrorCode.CHANNEL_UNAVAILABLE, "支付宝商户配置无效或尚未就绪");
        }
    }

    public String checkout(Profile profile, UUID order, BigDecimal amount, LocalDateTime expiresAt, String device) {
        boolean wap = profile.wapEnabled() && device != null && !"pc".equalsIgnoreCase(device);
        String method = wap ? "alipay.trade.wap.pay" : "alipay.trade.page.pay";
        String payPage = profile.publicOrigin() + "/pay/" + order;
        var content = new TreeMap<String, String>();
        content.put("out_trade_no", order.toString());
        content.put("subject", "AI Recharge 订单");
        content.put("total_amount", amount.setScale(2).toPlainString());
        content.put("product_code", wap ? "QUICK_WAP_WAY" : "FAST_INSTANT_TRADE_PAY");
        if (expiresAt != null) content.put("time_expire",
                expiresAt.atZone(ZoneId.systemDefault()).withZoneSameInstant(ALIPAY_ZONE).format(TIME));
        if (wap) content.put("quit_url", payPage);
        return profile.gateway() + "?" + signed(profile, method, content, payPage);
    }

    public boolean authenticCallback(Profile profile, Map<String, String> params) {
        return "RSA2".equals(params.get("sign_type")) && profile.appId().equals(params.get("app_id"))
                && profile.sellerId().equals(params.get("seller_id"))
                && verify(canonical(params, true), params.get("sign"), profile.alipayKey());
    }

    public JsonNode query(Profile profile, UUID order) {
        try {
            return http.post().uri(profile.gateway())
                    .contentType(new MediaType("application", "x-www-form-urlencoded", UTF_8))
                    .body(signed(profile, "alipay.trade.query", Map.of("out_trade_no", order.toString()), null))
                    .exchange((request, response) -> {
                        if (!response.getStatusCode().is2xxSuccessful()) return null;
                        byte[] bytes = response.getBody().readNBytes(RESPONSE_LIMIT + 1);
                        if (bytes.length > RESPONSE_LIMIT) return null;
                        return verifiedQuery(new String(bytes, UTF_8), profile.alipayKey());
                    });
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    JsonNode verifiedQuery(String wire, PublicKey platformKey) {
        try (var parser = json.createParser(wire)) {
            parser.enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
            if (parser.nextToken() != JsonToken.START_OBJECT) return null;
            String payload = null;
            String signature = null;
            JsonToken token;
            while ((token = parser.nextToken()) == JsonToken.FIELD_NAME) {
                String field = parser.currentName();
                JsonToken value = parser.nextToken();
                if (RESPONSE_FIELD.equals(field) && value == JsonToken.START_OBJECT) {
                    int start = Math.toIntExact(parser.currentTokenLocation().getCharOffset());
                    parser.skipChildren();
                    int end = Math.toIntExact(parser.currentTokenLocation().getCharOffset()) + 1;
                    payload = wire.substring(start, end);
                } else if ("sign".equals(field) && value == JsonToken.VALUE_STRING) {
                    signature = parser.getText();
                } else {
                    parser.skipChildren();
                }
            }
            if (token != JsonToken.END_OBJECT || parser.nextToken() != null
                    || payload == null || !verify(payload, signature, platformKey)) return null;
            JsonNode data = json.readTree(payload);
            return "10000".equals(data.path("code").asText()) ? data : null;
        } catch (IOException | RuntimeException invalid) {
            return null;
        }
    }

    private String signed(Profile profile, String method, Map<String, String> content, String payPage) {
        try {
            var params = new TreeMap<String, String>();
            params.put("app_id", profile.appId());
            params.put("method", method);
            params.put("charset", "UTF-8");
            params.put("format", "JSON");
            params.put("timestamp", LocalDateTime.now(ALIPAY_ZONE).format(TIME));
            params.put("version", "1.0");
            params.put("sign_type", "RSA2");
            params.put("biz_content", json.writeValueAsString(content));
            if (payPage != null) {
                params.put("notify_url", profile.publicOrigin() + "/api/payments/webhook/alipay");
                params.put("return_url", payPage);
            }
            var signer = Signature.getInstance("SHA256withRSA");
            signer.initSign(profile.merchantKey());
            signer.update(canonical(params, false).getBytes(UTF_8));
            params.put("sign", Base64.getEncoder().encodeToString(signer.sign()));
            return params.entrySet().stream()
                    .map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), UTF_8))
                    .collect(Collectors.joining("&"));
        } catch (IOException | GeneralSecurityException error) {
            throw new BusinessException(ErrorCode.CHANNEL_UNAVAILABLE, "支付宝请求签名失败");
        }
    }

    static String canonical(Map<String, String> params, boolean callback) {
        return new TreeMap<>(params).entrySet().stream()
                .filter(e -> !"sign".equals(e.getKey()) && (!callback || !"sign_type".equals(e.getKey())))
                .filter(e -> e.getValue() != null && !e.getValue().isEmpty())
                .map(e -> e.getKey() + "=" + e.getValue())
                .collect(Collectors.joining("&"));
    }

    private static boolean verify(String input, String encoded, PublicKey key) {
        if (encoded == null || encoded.length() > 1500) return false;
        try {
            var verifier = Signature.getInstance("SHA256withRSA");
            verifier.initVerify(key);
            verifier.update(input.getBytes(UTF_8));
            return verifier.verify(Base64.getDecoder().decode(encoded));
        } catch (GeneralSecurityException | IllegalArgumentException invalid) {
            return false;
        }
    }

    private static String readSmall(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 16384)
            throw new IOException();
        return Files.readString(file);
    }

    private static byte[] pem(Path file, String label) throws IOException {
        String source = readSmall(file).trim();
        String begin = "-----BEGIN " + label + "-----";
        String end = "-----END " + label + "-----";
        if (!source.startsWith(begin) || !source.endsWith(end)) throw new IOException();
        return Base64.getDecoder().decode(source.substring(begin.length(), source.length() - end.length())
                .replaceAll("\\s+", ""));
    }
}
