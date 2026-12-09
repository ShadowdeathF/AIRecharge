package com.airecharge.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Base64;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AlipayGatewayTest {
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
