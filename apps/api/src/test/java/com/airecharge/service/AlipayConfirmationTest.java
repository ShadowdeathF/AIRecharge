package com.airecharge.service;

import com.airecharge.constant.OrderStatus;
import com.airecharge.entity.Order;
import com.airecharge.entity.WebhookEvent;
import com.airecharge.repository.OrderRepository;
import com.airecharge.repository.WebhookEventRepository;
import com.airecharge.service.impl.PaymentServiceImpl;
import com.airecharge.service.impl.WebhookServiceImpl;
import com.airecharge.wallet.PaidOrderService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class AlipayConfirmationTest {
    @Test
    void confirmsOnlyTheSignedMerchantOrderAndMatchingQueryOnce() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var platform = generator.generateKeyPair();
        var profile = new AlipayGateway.Profile("2026000000000001", "2088000000000001",
                "https://example.invalid", "https://openapi.alipay.com/gateway.do",
                false, null, platform.getPublic());
        var json = new ObjectMapper();
        var bank = spy(new AlipayGateway(json, "", false));
        var orders = mock(OrderRepository.class);
        var events = mock(WebhookEventRepository.class);
        var payments = mock(PaymentServiceImpl.class);
        var settlement = mock(PaidOrderService.class);
        var callbacks = new WebhookServiceImpl(events, orders, null, payments, settlement, bank);
        var order = new Order();
        order.setId(UUID.randomUUID());
        order.setStatus(OrderStatus.PENDING);
        order.setPaymentMethod("alipay");
        order.setActualAmount(new BigDecimal("1.20"));
        order.setExpiresAt(LocalDateTime.now().plusMinutes(3));
        when(orders.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));
        when(payments.alipayConfirmationConfig(order)).thenReturn(profile);
        String trade = "202612090000000000000001";
        var parameters = new HashMap<>(Map.of("trade_no", trade, "out_trade_no", order.getId().toString(),
                "app_id", profile.appId(), "seller_id", profile.sellerId(), "total_amount", "1.20",
                "trade_status", "TRADE_SUCCESS", "sign_type", "RSA2"));
        var signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(platform.getPrivate());
        signer.update(AlipayGateway.canonical(parameters, true).getBytes(StandardCharsets.UTF_8));
        parameters.put("sign", Base64.getEncoder().encodeToString(signer.sign()));
        var result = json.createObjectNode()
                .put("out_trade_no", order.getId().toString()).put("trade_no", trade)
                .put("total_amount", "1.21").put("trade_status", "TRADE_SUCCESS");
        doReturn(result).when(bank).query(profile, order.getId());
        assertEquals("failure", callbacks.processAlipayCallback(parameters));
        verifyNoInteractions(settlement);

        result.put("total_amount", "1.20");
        assertEquals("success", callbacks.processAlipayCallback(parameters));
        verify(settlement).confirmLocked(order);
        var event = new WebhookEvent();
        event.setOrderId(order.getId());
        event.setProcessResult("SUCCESS");
        when(events.findByEventId("alipay_" + trade)).thenReturn(Optional.of(event));
        assertEquals("success", callbacks.processAlipayCallback(parameters));
        parameters.put("seller_id", "2088000000000002");
        assertEquals("failure", callbacks.processAlipayCallback(parameters));
        verifyNoMoreInteractions(settlement);
    }
}
