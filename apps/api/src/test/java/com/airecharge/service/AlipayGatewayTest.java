package com.airecharge.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AlipayGatewayTest {
    @Test
    void buildsAndSignsDesktopAndMobileCheckoutForTheSameOrder() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var merchant = generator.generateKeyPair();
        var gateway = new AlipayGateway(new ObjectMapper(), "", false);
        var profile = new AlipayGateway.Profile("2026000000000001", "2088000000000001",
                "https://store.invalid", "https://openapi.alipay.com/gateway.do",
                true, merchant.getPrivate(), null);
        UUID order = UUID.randomUUID();
        for (String device : new String[]{"pc", "alipay"}) {
            var url = URI.create(gateway.checkout(profile, order, new BigDecimal("1.20"), null, device));
            var fields = new java.util.HashMap<String, String>();
            for (String pair : url.getRawQuery().split("&")) {
                String[] parts = pair.split("=", 2);
                fields.put(parts[0], URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
            }
            boolean desktop = "pc".equals(device);
            assertEquals("openapi.alipay.com", url.getHost());
            assertEquals(desktop ? "alipay.trade.page.pay" : "alipay.trade.wap.pay", fields.get("method"));
            var content = new ObjectMapper().readTree(fields.get("biz_content"));
            assertEquals(desktop ? "FAST_INSTANT_TRADE_PAY" : "QUICK_WAP_WAY", content.path("product_code").asText());
            assertEquals(order.toString(), content.path("out_trade_no").asText());
            assertEquals("1.20", content.path("total_amount").asText());
            assertEquals("https://store.invalid/api/payments/webhook/alipay", fields.get("notify_url"));
            var signature = Signature.getInstance("SHA256withRSA");
            signature.initVerify(merchant.getPublic());
            signature.update(AlipayGateway.canonical(fields, false).getBytes(StandardCharsets.UTF_8));
            assertTrue(signature.verify(Base64.getDecoder().decode(fields.get("sign"))));
        }
    }

    @Test
    void verifiesExactQueryResponseAndRejectsTampering() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var platform = generator.generateKeyPair();
        String response = "{ \"code\":\"10000\",\"trade_status\":\"TRADE_SUCCESS\",\"total_amount\":\"1.00\" }";
        var signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(platform.getPrivate());
        signature.update(response.getBytes(StandardCharsets.UTF_8));
        String encoded = Base64.getEncoder().encodeToString(signature.sign());
        String wire = "{\"alipay_trade_query_response\":" + response + ",\"sign\":\"" + encoded + "\"}";
        var gateway = new AlipayGateway(new ObjectMapper(), "", false);
        assertEquals("1.00", gateway.verifiedQuery(wire, platform.getPublic()).path("total_amount").asText());
        assertNull(gateway.verifiedQuery(wire.replace("1.00", "2.00"), platform.getPublic()));
        assertNull(gateway.verifiedQuery(wire.replace("\"sign\":", "\"sign\":\"duplicate\",\"sign\":"), platform.getPublic()));
        assertNull(gateway.verifiedQuery("{\"alipay_trade_query_response\":" + response + "}", platform.getPublic()));
    }

    @Test
    void signsRawFormValuesInSortedOrder() {
        assertEquals("app_id=123&biz_content={\"subject\":\"甲&乙\"}&sign_type=RSA2",
                AlipayGateway.canonical(Map.of("sign", "ignored", "sign_type", "RSA2",
                        "app_id", "123", "biz_content", "{\"subject\":\"甲&乙\"}", "empty", ""), false));
        assertEquals("app_id=123&seller_id=456", AlipayGateway.canonical(Map.of(
                "app_id", "123", "seller_id", "456", "sign_type", "RSA2", "sign", "ignored"), true));
    }
}
