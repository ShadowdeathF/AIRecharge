package com.airecharge.service.impl;

import com.airecharge.constant.OrderStatus;
import com.airecharge.entity.*;
import com.airecharge.exception.BusinessException;
import com.airecharge.repository.*;
import com.airecharge.service.*;
import com.airecharge.wallet.PaidOrderService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class WebhookServiceImpl implements WebhookService {
    private final WebhookEventRepository events;
    private final OrderRepository orders;
    private final EpayService epay;
    private final PaymentServiceImpl payments;
    private final PaidOrderService settlement;
    private final AlipayGateway alipay;

    @Override
    @Transactional
    public String processEpayCallback(Map<String,String> params) {
        String trade = params.get("trade_no");
        if (trade == null || trade.isBlank() || trade.length() > 120) return "FAIL";
        UUID id;
        try {
            id = UUID.fromString(Objects.toString(params.get("out_trade_no"), ""));
        } catch (IllegalArgumentException invalid) {
            return "FAIL";
        }
        Order order = orders.findByIdForUpdate(id).orElse(null);
        var config = config(order);
        if (config == null || !config.pid().equals(params.get("pid"))
                || !expectedType(order).equals(params.get("type"))
                || !epay.verifySign(config.key(), params, params.get("sign"))
                || !matchesAmount(order, params.get("money"))
                || !matchesTrade(order, trade)) return "FAIL";
        if (!"TRADE_SUCCESS".equals(params.get("trade_status"))) return "FAIL";

        WebhookEvent event = events.findByEventId("epay_" + trade).orElse(null);
        if (event != null) {
            if (!id.equals(event.getOrderId())) return "FAIL";
            if ("SUCCESS".equals(event.getProcessResult())) return "SUCCESS";
        }
        return verifyAndSettle(order, config, trade) ? "SUCCESS" : "FAIL";
    }

    @Transactional
    public void refresh(UUID id) {
        Order order = orders.findByIdForUpdate(id).orElse(null);
        if (order == null || order.getStatus() != OrderStatus.PENDING) return;
        var config = config(order);
        if (config != null) {
            verifyAndSettle(order, config, order.getEpayTradeNo());
            return;
        }
        var direct = alipayConfig(order);
        if (direct != null) verifyAlipayAndSettle(order, direct, order.getEpayTradeNo());
    }

    private boolean verifyAndSettle(Order order, EpayService.ChannelConfig config, String expectedTrade) {
        var query = epay.queryOrder(config, order.getId().toString());
        if (query == null || !("1".equals(query.tradeStatus()) || "TRADE_SUCCESS".equals(query.tradeStatus()))
                || !order.getId().toString().equals(query.businessId())
                || query.pid() != null && !config.pid().equals(query.pid())
                || query.tradeNo() == null || query.tradeNo().isBlank() || query.tradeNo().length() > 120
                || expectedTrade != null && !expectedTrade.equals(query.tradeNo())
                || !matchesAmount(order, query.money())) return false;
        return settle(order, "epay_", query.tradeNo());
    }

    @Override
    @Transactional
    public String processAlipayCallback(Map<String, String> params) {
        String trade = params.get("trade_no");
        String externalOrder = params.get("out_trade_no");
        if (!validAlipayTrade(trade) || externalOrder == null || externalOrder.length() != 36
                || !paidAlipayStatus(params.get("trade_status"))) return "failure";
        UUID id;
        try {
            id = UUID.fromString(externalOrder);
        } catch (IllegalArgumentException invalid) {
            return "failure";
        }
        if (!id.toString().equals(externalOrder)) return "failure";
        Order order = orders.findByIdForUpdate(id).orElse(null);
        var profile = alipayConfig(order);
        if (profile == null || !alipay.authenticCallback(profile, params)
                || !matchesAmount(order, params.get("total_amount")) || !matchesTrade(order, trade)) return "failure";
        WebhookEvent event = events.findByEventId("alipay_" + trade).orElse(null);
        if (event != null) {
            if (!id.equals(event.getOrderId())) return "failure";
            if ("SUCCESS".equals(event.getProcessResult()) || "LATE_PAYMENT_REVIEW".equals(event.getProcessResult()))
                return "success";
        }
        return verifyAlipayAndSettle(order, profile, trade) ? "success" : "failure";
    }

    private boolean verifyAlipayAndSettle(Order order, AlipayGateway.Profile profile, String expectedTrade) {
        var query = alipay.query(profile, order.getId());
        if (query == null) return false;
        String trade = query.path("trade_no").asText();
        return paidAlipayStatus(query.path("trade_status").asText())
                && order.getId().toString().equals(query.path("out_trade_no").asText())
                && (!query.hasNonNull("seller_id") || profile.sellerId().equals(query.path("seller_id").asText()))
                && validAlipayTrade(trade) && (expectedTrade == null || expectedTrade.isBlank() || expectedTrade.equals(trade))
                && matchesAmount(order, query.path("total_amount").asText())
                && settle(order, "alipay_", trade);
    }

    private AlipayGateway.Profile alipayConfig(Order order) {
        if (order == null || !"alipay".equals(order.getPaymentMethod())) return null;
        try {
            return payments.alipayConfirmationConfig(order);
        } catch (BusinessException unavailable) {
            return null;
        }
    }

    private static boolean paidAlipayStatus(String status) {
        return "TRADE_SUCCESS".equals(status) || "TRADE_FINISHED".equals(status);
    }

    private static boolean validAlipayTrade(String number) {
        return number != null && number.matches("[0-9]{16,64}");
    }

    private boolean settle(Order order, String provider, String trade) {
        String eventId = provider + trade;
        WebhookEvent event = events.findByEventId(eventId).orElseGet(WebhookEvent::new);
        if (event.getOrderId() != null && !order.getId().equals(event.getOrderId())) return false;
        event.setEventId(eventId);
        event.setOrderId(order.getId());
        event.setChannelCode(order.getPaymentMethod());
        event.setPayload(null);
        if (order.getStatus() == OrderStatus.EXPIRED || (order.getStatus() == OrderStatus.PENDING
                && order.getExpiresAt() != null && !order.getExpiresAt().isAfter(LocalDateTime.now()))) {
            event.setProcessResult("LATE_PAYMENT_REVIEW");
        } else {
            if (order.getStatus() == OrderStatus.PENDING) {
                order.setEpayTradeNo(trade);
                settlement.confirmLocked(order);
            }
            event.setProcessResult("SUCCESS");
        }
        events.save(event);
        return true;
    }

    private EpayService.ChannelConfig config(Order order) {
        if (order == null || !("alipay".equals(order.getPaymentMethod()) || "wechat".equals(order.getPaymentMethod()))) return null;
        return payments.confirmationConfig(order);
    }

    private static String expectedType(Order order) {
        return "wechat".equals(order.getPaymentMethod()) ? "wxpay" : "alipay";
    }

    private static boolean matchesTrade(Order order, String trade) {
        return order.getEpayTradeNo() == null || order.getEpayTradeNo().isBlank() || order.getEpayTradeNo().equals(trade);
    }

    private static boolean matchesAmount(Order order, String raw) {
        if (raw == null || !raw.matches("[0-9]{1,12}(\\.[0-9]{1,2})?")) return false;
        return order.getActualAmount().compareTo(new BigDecimal(raw)) == 0;
    }
}
