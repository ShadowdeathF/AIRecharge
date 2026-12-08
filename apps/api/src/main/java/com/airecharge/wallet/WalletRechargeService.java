package com.airecharge.wallet;

import static com.airecharge.finance.FinanceSupport.bad;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.airecharge.common.PageResult;
import com.airecharge.constant.*;
import com.airecharge.entity.Order;
import com.airecharge.finance.FinanceSupport;
import com.airecharge.invoice.InvoiceService;
import com.airecharge.repository.*;
import com.airecharge.service.PaymentService;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;

@Service
@RequiredArgsConstructor
public class WalletRechargeService {
    private final WalletService wallets;
    private final WalletConfigService settings;
    private final OrderRepository orders;
    private final WalletRechargeRepository recharges;
    private final PaymentService payments;
    private final InvoiceService invoices;
    private final ObjectMapper mapper;
    private final SiteConfigRepository siteConfig;
    private final org.springframework.transaction.support.TransactionTemplate transactions;

    public record Input(
            BigDecimal amount,
            String invoiceType,
            Map<String, Object> invoiceInfo,
            String paymentMethod,
            String idempotencyKey,
            String device) {}

    public Map<String, Object> create(UUID owner, Input input, String ip) {
        // Commit the merchant order before any network request; a retry reuses this order even
        // after a gateway timeout.
        UUID orderId = transactions.execute(tx -> prepare(owner, input, ip));
        return transactions.execute(
                tx -> {
                    var order = orders.findByIdForUpdate(orderId).orElseThrow();
                    return result(recharges.findById(orderId).orElseThrow(), order, input.device());
                });
    }

    private UUID prepare(UUID owner, Input input, String ip) {
        var user = wallets.lockActiveUser(owner);
        String key =
                "recharge/"
                        + owner
                        + "/"
                        + FinanceSupport.text(input.idempotencyKey(), 100, "请求编号");
        var details = invoices.validateDetails(input.invoiceType(), input.invoiceInfo());
        var previous = orders.findByIdempotencyKey(key);
        if (previous.isPresent()) {
            var order = previous.get();
            var top = recharges.findById(order.getId()).orElseThrow();
            if (!owner.equals(order.getUserId())
                    || !top.getInvoiceType().equals(input.invoiceType())
                    || input.amount() == null
                    || top.getCreditedAmount().compareTo(input.amount()) != 0
                    || !order.getPaymentMethod().equals(input.paymentMethod())
                    || !details.equals(readSnapshot(top))) throw bad("请求编号已用于不同充值订单");
            return order.getId();
        }
        var config = settings.requireEnabled();
        if (!"ACTIVE".equals(wallets.account(owner).getStatus())) throw bad("账户暂不能发起充值");
        BigDecimal fee = config.surcharge(input.amount(), input.invoiceType());
        if (!Set.of("alipay", "wechat", "mock")
                .contains(Objects.toString(input.paymentMethod(), ""))) throw bad("充值须选择外部支付渠道");
        int maxPending = configInt("max_pending_orders_per_user", 5);
        if (orders.countByUserIdAndStatus(owner, OrderStatus.PENDING) >= maxPending)
            throw bad("待支付订单过多，请先处理已有订单");
        Order order = new Order();
        order.setUserId(owner);
        order.setEmail(user.getEmail());
        order.setOrderType(OrderType.WALLET_RECHARGE);
        order.setPaymentMethod(input.paymentMethod());
        order.setIdempotencyKey(key);
        order.setTotalAmount(input.amount().add(fee));
        order.setActualAmount(order.getTotalAmount());
        order.setClientIp(ip);
        order.setExpiresAt(LocalDateTime.now().plusMinutes(configInt("order_expire_minutes", 15)));
        payments.captureChannel(order);
        orders.save(order);
        var top = new WalletRechargeOrder();
        top.setOrderId(order.getId());
        top.setUserId(owner);
        top.setInvoiceType(input.invoiceType());
        top.setCreditedAmount(input.amount());
        top.setSurchargeRate(config.rate(input.invoiceType()));
        top.setSurchargeAmount(fee);
        try {
            top.setInvoiceSnapshot(mapper.writeValueAsString(details));
        } catch (Exception ex) {
            throw bad("开票资料无效");
        }
        recharges.save(top);
        return order.getId();
    }

    private int configInt(String key, int fallback) {
        return siteConfig
                .findByConfigKey(key)
                .map(
                        row -> {
                            try {
                                return Math.max(1, Integer.parseInt(row.getConfigValue()));
                            } catch (NumberFormatException ignored) {
                                return fallback;
                            }
                        })
                .orElse(fallback);
    }

    private Map<String, Object> result(WalletRechargeOrder top, Order order, String device) {
        var data = new LinkedHashMap<>(view(top, order));
        data.put(
                "order",
                Map.of(
                        "id",
                        order.getId(),
                        "order_type",
                        order.getOrderType(),
                        "status",
                        order.getStatus(),
                        "actual_amount",
                        order.getActualAmount(),
                        "expires_at",
                        order.getExpiresAt(),
                        "payment_method",
                        order.getPaymentMethod()));
        data.put(
                "payment",
                order.getStatus() == OrderStatus.PENDING
                                && order.getExpiresAt().isAfter(LocalDateTime.now())
                        ? payments.createPayment(
                                order.getId(),
                                order.getPaymentMethod(),
                                order.getActualAmount(),
                                device)
                        : Map.of("order_id", order.getId()));
        return data;
    }

    static Map<String, Object> view(WalletRechargeOrder top, Order order) {
        return Map.of(
                "order_id",
                order.getId(),
                "user_id",
                top.getUserId(),
                "credited_amount",
                top.getCreditedAmount(),
                "surcharge_rate",
                top.getSurchargeRate(),
                "surcharge_amount",
                top.getSurchargeAmount(),
                "invoice_type",
                top.getInvoiceType(),
                "actual_amount",
                order.getActualAmount(),
                "status",
                order.getStatus(),
                "payment_method",
                order.getPaymentMethod(),
                "created_at",
                order.getCreatedAt());
    }

    static Map<String, Object> readSnapshot(WalletRechargeOrder row, ObjectMapper mapper) {
        try {
            return mapper.readValue(row.getInvoiceSnapshot(), new TypeReference<>() {});
        } catch (Exception e) {
            throw new IllegalStateException("开票快照读取失败", e);
        }
    }

    private Map<String, Object> readSnapshot(WalletRechargeOrder row) {
        return readSnapshot(row, mapper);
    }

    @Transactional(readOnly = true)
    public PageResult<?> list(UUID user, int page, int size) {
        var paging = WalletService.page(page, size);
        var rows = user == null ? recharges.listAll(paging) : recharges.listUser(user, paging);
        return PageResult.of(
                rows,
                rows.stream().map(r -> view((WalletRechargeOrder) r[0], (Order) r[1])).toList());
    }
}
