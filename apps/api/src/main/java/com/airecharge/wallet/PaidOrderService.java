package com.airecharge.wallet;

import static com.airecharge.finance.FinanceSupport.bad;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.airecharge.constant.*;
import com.airecharge.entity.Order;
import com.airecharge.finance.FinanceOrderEvent;
import com.airecharge.finance.FinanceSupport;
import com.airecharge.invoice.InvoiceService;
import com.airecharge.recharge.NotificationService;
import com.airecharge.repository.*;

import lombok.RequiredArgsConstructor;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class PaidOrderService {
    private final WalletService wallets;
    private final WalletConfigService config;
    private final WalletRechargeRepository recharges;
    private final OrderRepository orders;
    private final OrderItemRepository items;
    private final WalletLedgerRepository ledger;
    private final com.airecharge.recharge.RechargeWorkflow fulfillment;
    private final NotificationService notifications;
    private final InvoiceService invoices;
    private final ApplicationEventPublisher events;
    private final ObjectMapper mapper;

    /** Caller holds the order write lock and has verified the external payment or wallet debit. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void confirmLocked(Order order) {
        if (order.getStatus() == OrderStatus.PAID || order.getStatus() == OrderStatus.DELIVERED)
            return;
        if (order.getStatus() != OrderStatus.PENDING) throw bad("此订单不能确认支付");
        var now = LocalDateTime.now();
        order.setPaidAt(now);
        order.setStatus(OrderStatus.PAID);
        if (order.getOrderType() == OrderType.WALLET_RECHARGE) {
            var top = recharges.findById(order.getId()).orElseThrow(() -> bad("充值快照缺失"));
            if (!top.getUserId().equals(order.getUserId())
                    || top.getCreditedAmount()
                                    .add(top.getSurchargeAmount())
                                    .compareTo(order.getActualAmount())
                            != 0) throw bad("充值订单与应付金额不一致");
            wallets.post(
                    top.getUserId(),
                    "RECHARGE",
                    order.getId(),
                    top.getCreditedAmount(),
                    null,
                    "充值到账");
            invoices.createForTopUp(
                    top.getUserId(),
                    order.getId(),
                    top.getInvoiceType(),
                    WalletRechargeService.readSnapshot(top, mapper),
                    order.getActualAmount(),
                    top.getSurchargeAmount());
            order.setStatus(OrderStatus.DELIVERED);
            order.setDeliveredAt(now);
            notify(
                    order,
                    "recharge",
                    "余额充值到账",
                    "充值到账 " + top.getCreditedAmount().toPlainString() + " 元");
        } else {
            events.publishEvent(new FinanceOrderEvent(order.getId()));
            notify(
                    order,
                    "paid",
                    "商品订单已支付",
                    "已收到商品订单付款 " + order.getActualAmount().toPlainString() + " 元");
        }
        orders.save(order);
    }

    @Transactional
    public void payFromWallet(UUID orderId, UUID owner) {
        var order = orders.findByIdForUpdate(orderId).orElseThrow(() -> bad("订单不存在"));
        if (owner == null
                || !owner.equals(order.getUserId())
                || !"wallet".equals(order.getPaymentMethod())
                || order.getOrderType() == OrderType.WALLET_RECHARGE) throw bad("此订单不能使用余额支付");
        if (order.getStatus() == OrderStatus.PAID || order.getStatus() == OrderStatus.DELIVERED)
            return;
        config.requireEnabled();
        if (order.getStatus() != OrderStatus.PENDING
                || order.getExpiresAt() == null
                || !order.getExpiresAt().isAfter(LocalDateTime.now())) throw bad("待付款订单已失效");
        if (order.getActualAmount() == null || order.getActualAmount().signum() <= 0)
            throw bad("支付金额无效");
        wallets.post(owner, "PURCHASE", orderId, order.getActualAmount().negate(), null, "余额购买商品");
        order.setPaymentFeeRate(BigDecimal.ZERO);
        order.setPaymentFeeAmount(BigDecimal.ZERO);
        confirmLocked(order);
    }

    @Transactional
    public OrderStatus refund(UUID orderId, UUID actor, String reason) {
        var note = FinanceSupport.text(reason, 500, "退款原因");
        var order = orders.findByIdForUpdate(orderId).orElseThrow(() -> bad("订单不存在"));
        if (!"wallet".equals(order.getPaymentMethod()) || actor == null) throw bad("仅支持原路退回余额支付款");
        if (order.getStatus() == OrderStatus.REFUNDED) return order.getStatus();
        var lines = items.findByOrderId(orderId);
        if (order.getStatus() != OrderStatus.PAID
                || order.getDeliveredAt() != null
                || lines.isEmpty()
                || ledger.issuedOrProcessingKeys(orderId) > 0)
            throw bad("订单已交付、兑换中或缺少商品明细，请核对履约记录");
        fulfillment.cancelForRefund(order, actor);
        wallets.post(order.getUserId(), "REFUND", orderId, order.getActualAmount(), actor, note);
        order.setStatus(OrderStatus.REFUNDED);
        notify(
                order,
                "refund",
                "订单退款已到账",
                "退款 " + order.getActualAmount().toPlainString() + " 元已退回余额账户");
        return order.getStatus();
    }

    private void notify(Order order, String kind, String title, String message) {
        if (order.getEmail() != null && !order.getEmail().isBlank())
            notifications.enqueue(
                    kind + "/" + order.getId(),
                    order.getEmail(),
                    title,
                    message + "。订单号 " + order.getId());
    }
}
