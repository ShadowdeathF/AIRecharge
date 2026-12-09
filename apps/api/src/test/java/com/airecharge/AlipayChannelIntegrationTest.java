package com.airecharge;

import com.airecharge.constant.OrderStatus;
import com.airecharge.constant.OrderType;
import com.airecharge.entity.Order;
import com.airecharge.repository.OrderRepository;
import com.airecharge.service.AdminPaymentChannelService;
import com.airecharge.service.AlipayGateway;
import com.airecharge.service.PaymentService;
import com.airecharge.service.impl.PaymentServiceImpl;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:alipay_channels")
@AutoConfigureMockMvc
@Transactional
class AlipayChannelIntegrationTest {
    @Autowired AdminPaymentChannelService admin;
    @Autowired PaymentService payments;
    @Autowired PaymentServiceImpl checkout;
    @Autowired OrderRepository orders;
    @Autowired MockMvc mvc;
    @MockBean AlipayGateway gateway;

    @Test
    void usesTheEnabledProviderAndConfirmsViaTheOriginalMerchantProfile() throws Exception {
        var first = new AlipayGateway.Profile("2026000000000001", "2088000000000001",
                "https://store.invalid", "https://openapi.alipay.com/gateway.do", false, null, null);
        var second = new AlipayGateway.Profile("2026000000000002", "2088000000000002",
                "https://store.invalid", "https://openapi.alipay.com/gateway.do", false, null, null);
        when(gateway.profile("first")).thenReturn(first);
        when(gateway.profile("second")).thenReturn(second);
        admin.createChannel(Map.of("channel_code", "alipay", "channel_name", "旧渠道", "is_enabled", false));
        admin.createChannel(Map.of("channel_code", "alipay", "channel_name", "支付宝",
                "provider_type", "native_alipay", "config_data", Map.of("profile", "first")));
        var order = new Order();
        order.setOrderType(OrderType.DIRECT);
        order.setPaymentMethod("alipay");
        order.setActualAmount(BigDecimal.TEN);
        order.setTotalAmount(BigDecimal.TEN);
        order.setExpiresAt(LocalDateTime.now().plusMinutes(10));
        payments.captureChannel(order);
        orders.saveAndFlush(order);
        assertNotNull(order.getEpayRevisionId());
        assertNull(checkout.confirmationConfig(order));
        assertEquals(first, checkout.alipayConfirmationConfig(order));

        when(gateway.checkout(eq(first), eq(order.getId()), eq(BigDecimal.TEN), any(), isNull()))
                .thenReturn("https://openapi.alipay.com/gateway.do?method=alipay.trade.page.pay");
        assertTrue(payments.createPayment(order.getId(), "alipay", BigDecimal.TEN)
                .get("pay_url").toString().contains("alipay.trade.page.pay"));

        @SuppressWarnings("unchecked")
        var channel = (Map<String, Object>) admin.listChannels().stream()
                .filter(row -> "native_alipay".equals(((Map<?, ?>) row).get("provider_type")))
                .findFirst().orElseThrow();
        admin.updateChannel((java.util.UUID) channel.get("id"), Map.of("config_data", Map.of("profile", "second")));
        assertEquals(first, checkout.alipayConfirmationConfig(order));

        String trade = "202612090000000000000001";
        when(gateway.authenticCallback(eq(first), any())).thenReturn(true);
        when(gateway.query(first, order.getId())).thenReturn(new ObjectMapper().createObjectNode()
                .put("out_trade_no", order.getId().toString()).put("trade_no", trade)
                .put("trade_status", "TRADE_SUCCESS").put("total_amount", "10.00"));
        var notify = post("/payments/webhook/alipay").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("out_trade_no", order.getId().toString()).param("trade_no", trade)
                .param("trade_status", "TRADE_SUCCESS").param("total_amount", "10.00");
        mvc.perform(notify).andExpect(status().isOk()).andExpect(content().string("success"));
        assertEquals(OrderStatus.PAID, order.getStatus());
        verify(gateway).query(first, order.getId());
        verify(gateway, never()).query(eq(second), any());
    }
}
