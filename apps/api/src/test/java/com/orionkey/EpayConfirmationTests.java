package com.orionkey;

import com.orionkey.constant.OrderStatus;
import com.orionkey.entity.*;
import com.orionkey.repository.*;
import com.orionkey.service.EpayService;
import com.orionkey.service.impl.*;
import com.orionkey.wallet.PaidOrderService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class EpayConfirmationTests {
    final OrderRepository orders = mock(OrderRepository.class);
    final WebhookEventRepository events = mock(WebhookEventRepository.class);
    final PaymentChannelRepository channels = mock(PaymentChannelRepository.class);
    final EpayService epay = mock(EpayService.class);
    final PaymentServiceImpl payments = mock(PaymentServiceImpl.class);
    final PaidOrderService settlement = mock(PaidOrderService.class);
    final WebhookServiceImpl callbacks = new WebhookServiceImpl(events, orders, channels, epay, payments, settlement);
    final EpayService.ChannelConfig config = new EpayService.ChannelConfig("merchant", "fixture", "https://gateway.invalid", "", "");
    final Order order = new Order();
    final Map<String,String> params = new HashMap<>();

    @BeforeEach void setup() {
        order.setId(UUID.randomUUID());
        order.setPaymentMethod("alipay");
        order.setEpayTradeNo("trade");
        order.setExpiresAt(LocalDateTime.now().plusMinutes(10));
        order.setActualAmount(new BigDecimal("105.00"));
        PaymentChannel channel = new PaymentChannel();
        when(orders.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));
        when(channels.findByChannelCodeAndIsDeleted("alipay", 0)).thenReturn(Optional.of(channel));
        when(payments.buildChannelConfig(channel)).thenReturn(config);
        params.putAll(Map.of("trade_no","trade","out_trade_no",order.getId().toString(),"pid","merchant","type","alipay",
                "trade_status","TRADE_SUCCESS","money","105","sign","signature","sign_type","MD5"));
        when(epay.verifySign("fixture", params, "signature")).thenReturn(true);
    }

    @Test void settlesVerifiedResultOnce() {
        query("105.00", order.getId().toString());
        assertEquals("SUCCESS", callbacks.processEpayCallback(params));
        verify(settlement).confirmLocked(order);
        WebhookEvent recorded = new WebhookEvent();
        recorded.setOrderId(order.getId());
        recorded.setProcessResult("SUCCESS");
        when(events.findByEventId("epay_trade")).thenReturn(Optional.of(recorded));
        assertEquals("SUCCESS", callbacks.processEpayCallback(params));
        verifyNoMoreInteractions(settlement);
    }

    @Test void rejectsBadSignatureEvenForRepeatedEvent() {
        when(epay.verifySign("fixture",params,"signature")).thenReturn(false);
        assertEquals("FAIL", callbacks.processEpayCallback(params));
        verifyNoInteractions(settlement);
    }

    @Test void refusesIncompleteOrConflictingQueryEvidence() {
        for (String amount : Arrays.asList(null, "", "invalid", "100")) {
            query(amount, order.getId().toString());
            assertEquals("FAIL", callbacks.processEpayCallback(params));
        }
        query("105", UUID.randomUUID().toString());
        assertEquals("FAIL", callbacks.processEpayCallback(params));
        verifyNoInteractions(settlement);
    }

    @Test void checksSignedAmountMerchantAndChannelBeforeAccepting() {
        query("105", order.getId().toString());
        for (String key : List.of("pid", "money", "type", "trade_no")) {
            String original = params.put(key,"invalid");
            assertEquals("FAIL", callbacks.processEpayCallback(params));
            params.put(key,original);
        }
        verifyNoInteractions(settlement);
    }

    private void query(String amount, String businessId) {
        when(epay.queryOrder(config,order.getId().toString()))
                .thenReturn(new EpayService.OrderQueryResult("1",amount,"trade",businessId,"merchant"));
    }
}
