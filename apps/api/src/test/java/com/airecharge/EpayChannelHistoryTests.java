package com.airecharge;

import com.airecharge.constant.*;
import com.airecharge.entity.*;
import com.airecharge.repository.*;
import com.airecharge.service.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties="spring.datasource.url=jdbc:h2:mem:channel_history;MODE=PostgreSQL")
@Transactional
class EpayChannelHistoryTests {
    @Autowired PaymentService payments;
    @Autowired AdminPaymentChannelService admin;
    @Autowired WebhookService callbacks;
    @Autowired PaymentChannelRepository channels;
    @Autowired OrderRepository orders;
    @Autowired WebhookEventRepository events;
    @MockBean EpayService gateway;

    @Test void rotationKeepsExistingPaymentAndUsesNewMerchantForNewOrders() {
        var channel = createChannel();
        var first = checkout("first");
        admin.updateChannel(channel.getId(), Map.of("config_data", config("second")));
        var next = checkout("second");
        assertEquals("SUCCESS", confirm(first,"first"));
        assertEquals("SUCCESS", confirm(next,"second"));
        assertEquals(OrderStatus.PAID, first.getStatus());
        assertEquals(OrderStatus.PAID, next.getStatus());
    }

    @Test void deletedChannelStillRecordsLateMoneyAgainstItsOriginalOrder() {
        var channel = createChannel();
        var first = checkout("first");
        first.setStatus(OrderStatus.EXPIRED);
        admin.deleteChannel(channel.getId());
        assertEquals("SUCCESS", confirm(first,"first"));
        assertEquals("LATE_PAYMENT_REVIEW", events.findByEventId("epay_trade-first").orElseThrow().getProcessResult());
        assertEquals(OrderStatus.EXPIRED, first.getStatus());
        assertNull(first.getPaidAt());
    }

    @Test void disabledChannelRejectsNewOrdersButConfirmsAlreadyIssuedPayment() {
        var channel = createChannel();
        var first = checkout("first");
        admin.updateChannel(channel.getId(), Map.of("is_enabled", false));
        assertEquals("SUCCESS", confirm(first,"first"));
        assertThrows(com.airecharge.exception.BusinessException.class, () -> checkout("second"));
    }

    private Map<String,String> config(String merchant) {
        return Map.of("pid",merchant,"key","key-"+merchant,"api_url","https://"+merchant+".invalid/",
                "notify_url","https://store.invalid/callback","return_url","https://store.invalid/order/query");
    }

    private PaymentChannel createChannel() {
        admin.createChannel(Map.of("channel_code","alipay","channel_name","测试","config_data",config("first")));
        return channels.findByChannelCodeAndIsDeleted("alipay",0).orElseThrow();
    }

    private Order checkout(String merchant) {
        Order order = new Order();
        order.setOrderType(OrderType.DIRECT);
        order.setPaymentMethod("alipay");
        order.setTotalAmount(BigDecimal.TEN);
        order.setActualAmount(BigDecimal.TEN);
        order.setExpiresAt(LocalDateTime.now().plusMinutes(15));
        payments.captureChannel(order);
        orders.save(order);
        when(gateway.createPayment(argThat(c -> c!=null && merchant.equals(c.pid())),eq(order.getId().toString()),
                eq("alipay"),anyString(),eq(BigDecimal.TEN),isNull(),isNull())).thenReturn(
                new EpayService.EpayResult(1,"ok","trade-"+merchant,"https://pay.invalid/checkout",null));
        payments.createPayment(order.getId(),"alipay",BigDecimal.TEN);
        return order;
    }

    private String confirm(Order order,String merchant) {
        String id = order.getId().toString();
        String trade = "trade-"+merchant;
        Map<String,String> params = Map.of("pid",merchant,"type","alipay","trade_no",trade,"out_trade_no",id,
                "trade_status","TRADE_SUCCESS","money","10","sign","fixture");
        when(gateway.verifySign("key-"+merchant,params,"fixture")).thenReturn(true);
        when(gateway.queryOrder(argThat(c -> c!=null && merchant.equals(c.pid()) &&
                ("https://"+merchant+".invalid/").equals(c.apiUrl())),eq(id))).thenReturn(
                new EpayService.OrderQueryResult("1","10",trade,id,merchant));
        return callbacks.processEpayCallback(params);
    }
}
