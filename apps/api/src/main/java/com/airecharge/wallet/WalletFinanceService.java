package com.airecharge.wallet;

import static com.airecharge.finance.FinanceSupport.bad;

import com.airecharge.entity.Order;
import com.airecharge.entity.OrderItem;
import com.airecharge.finance.FinanceTradeService;
import com.airecharge.finance.entity.FinanceAdjustment;
import com.airecharge.finance.entity.FinanceTrade;

import jakarta.persistence.EntityManager;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

import java.math.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class WalletFinanceService {
    private final EntityManager db;
    private final FinanceTradeService trades;

    public record Filter(
            LocalDate start,
            LocalDate end,
            UUID userId,
            String method,
            UUID productId,
            String provider) {
        boolean includesAllProducts() {
            return productId == null && (provider == null || provider.isBlank());
        }

        boolean matches(OrderItem i) {
            return (productId == null || productId.equals(i.getProductId()))
                    && (provider == null
                            || provider.isBlank()
                            || provider.equals(i.getProviderCode()));
        }
    }

    private static void period(LocalDate start, LocalDate end) {
        if (start == null
                || end == null
                || end.isBefore(start)
                || ChronoUnit.DAYS.between(start, end) > 365) throw bad("请选择不超过一年的账期");
    }

    private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(2);

    private static class Totals {
        BigDecimal receipts = ZERO,
                simulated = ZERO,
                principal = ZERO,
                surcharge = ZERO,
                fees = ZERO,
                spent = ZERO,
                refunds = ZERO,
                sales = ZERO,
                cost = ZERO;
        long unknownFees, missingCosts;
    }

    public Map<String, Object> summary(Filter f) {
        period(f.start(), f.end());
        var totals = new Totals();
        aggregateOrders(f, false, totals);
        aggregateOrders(f, true, totals);
        totals.spent = ledgerTotal(f, "PURCHASE").negate();
        totals.refunds = ledgerTotal(f, "REFUND");
        var balanceQuery =
                db.createQuery(
                        "select coalesce(sum(w.availableBalance+w.frozenBalance),0) from UserWallet"
                            + " w"
                                + (f.userId() == null ? "" : " where w.userId=:owner"),
                        BigDecimal.class);
        if (f.userId() != null) balanceQuery.setParameter("owner", f.userId());
        var result = new LinkedHashMap<String, Object>();
        result.put("actual_receipts", totals.receipts);
        result.put("mock_receipts", totals.simulated);
        result.put("credited_amount", totals.principal);
        result.put("surcharge_amount", totals.surcharge);
        result.put("payment_fees", totals.fees);
        result.put("unknown_fee_count", totals.unknownFees);
        result.put("outstanding_balance", balanceQuery.getSingleResult());
        result.put("consumed_amount", totals.spent);
        result.put("refunded_amount", totals.refunds);
        result.put("sales_revenue", totals.sales);
        result.put("procurement_cost", totals.cost);
        result.put("missing_cost_count", totals.missingCosts);
        BigDecimal gross = totals.missingCosts == 0 ? totals.sales.subtract(totals.cost) : null;
        result.put("gross_profit", gross);
        result.put(
                "contribution_profit",
                gross != null && totals.unknownFees == 0
                        ? gross.add(totals.surcharge).subtract(totals.fees)
                        : null);
        return result;
    }

    /**
     * Batch-load immutable sale lines and accounting snapshots, including across mixed-product
     * carts.
     */
    private void aggregateOrders(Filter f, boolean delivered, Totals t) {
        String field = delivered ? "o.deliveredAt" : "o.paidAt";
        String hql =
                "select o from Order o where "
                        + field
                        + ">=:start and "
                        + field
                        + "<:end"
                        + (f.userId() == null ? "" : " and o.userId=:owner")
                        + (f.method() == null || f.method().isBlank()
                                ? ""
                                : " and o.paymentMethod=:method")
                        + (delivered
                                ? " and o.orderType<>com.airecharge.constant.OrderType.WALLET_RECHARGE"
                                      + " and o.status=com.airecharge.constant.OrderStatus.DELIVERED"
                                : "")
                        + " order by "
                        + field
                        + ",o.id";
        var query =
                db.createQuery(hql, Order.class)
                        .setParameter("start", f.start().atStartOfDay())
                        .setParameter("end", f.end().plusDays(1).atStartOfDay());
        if (f.userId() != null) query.setParameter("owner", f.userId());
        if (f.method() != null && !f.method().isBlank()) query.setParameter("method", f.method());
        int size = 250;
        for (int offset = 0; ; offset += size) {
            var batch = query.setFirstResult(offset).setMaxResults(size).getResultList();
            if (batch.isEmpty()) break;
            var ids = batch.stream().map(Order::getId).toList();
            var items =
                    db
                            .createQuery(
                                    "select i from OrderItem i where i.orderId in :ids order by"
                                        + " i.id",
                                    OrderItem.class)
                            .setParameter("ids", ids)
                            .getResultList()
                            .stream()
                            .collect(Collectors.groupingBy(OrderItem::getOrderId));
            var finance =
                    delivered
                            ? db
                                    .createQuery(
                                            "select t from FinanceTrade t where t.sourceOrderId in"
                                                + " :ids",
                                            FinanceTrade.class)
                                    .setParameter("ids", ids)
                                    .getResultList()
                                    .stream()
                                    .collect(
                                            Collectors.toMap(
                                                    FinanceTrade::getSourceOrderId, v -> v))
                            : Map.<UUID, FinanceTrade>of();
            var adjusted =
                    finance.isEmpty()
                            ? Map.<UUID, List<FinanceAdjustment>>of()
                            : db
                                    .createQuery(
                                            "select a from FinanceAdjustment a where a.tradeId in"
                                                + " :ids",
                                            FinanceAdjustment.class)
                                    .setParameter(
                                            "ids",
                                            finance.values().stream()
                                                    .map(FinanceTrade::getId)
                                                    .toList())
                                    .getResultList()
                                    .stream()
                                    .collect(Collectors.groupingBy(FinanceAdjustment::getTradeId));
            var topups =
                    delivered
                            ? Map.<UUID, WalletRechargeOrder>of()
                            : db
                                    .createQuery(
                                            "select r from WalletRechargeOrder r where r.orderId in"
                                                + " :ids",
                                            WalletRechargeOrder.class)
                                    .setParameter("ids", ids)
                                    .getResultList()
                                    .stream()
                                    .collect(
                                            Collectors.toMap(
                                                    WalletRechargeOrder::getOrderId, v -> v));
            for (Order order : batch) {
                var lines = items.getOrDefault(order.getId(), List.of());
                if (!f.includesAllProducts() && lines.stream().noneMatch(f::matches)) continue;
                BigDecimal value = share(order.getActualAmount(), lines, f);
                if ("mock".equals(order.getPaymentMethod())) {
                    if (!delivered) t.simulated = t.simulated.add(value);
                    continue;
                }
                if (delivered) {
                    var trade = finance.get(order.getId());
                    var adjustments =
                            trade == null
                                    ? List.<FinanceAdjustment>of()
                                    : adjusted.getOrDefault(trade.getId(), List.of());
                    BigDecimal revenue =
                            trade == null
                                    ? order.getActualAmount()
                                    : trade.getReceivedAmount()
                                            .add(
                                                    adjustments.stream()
                                                            .map(FinanceAdjustment::getIncomeDelta)
                                                            .reduce(ZERO, BigDecimal::add));
                    t.sales = t.sales.add(share(revenue, lines, f));
                    BigDecimal correctedCost =
                            adjustments.stream()
                                    .map(FinanceAdjustment::getCostDelta)
                                    .reduce(ZERO, BigDecimal::add);
                    BigDecimal cost = cost(trade, correctedCost, lines, f);
                    if (cost == null) t.missingCosts++;
                    else t.cost = t.cost.add(cost);
                    continue;
                }
                if ("wallet".equals(order.getPaymentMethod())) continue;
                t.receipts = t.receipts.add(value);
                if (order.getPaymentFeeAmount() == null) t.unknownFees++;
                else t.fees = t.fees.add(share(order.getPaymentFeeAmount(), lines, f));
                var top = topups.get(order.getId());
                if (top != null) {
                    t.principal = t.principal.add(top.getCreditedAmount());
                    t.surcharge = t.surcharge.add(top.getSurchargeAmount());
                }
            }
            db.clear();
            if (batch.size() < size) break;
        }
    }

    private BigDecimal cost(
            FinanceTrade trade, BigDecimal correction, List<OrderItem> lines, Filter f) {
        if (trade == null) return null;
        if (f.includesAllProducts())
            return trade.getCostAmount() == null ? null : trade.getCostAmount().add(correction);
        Set<String> keys =
                lines.stream()
                        .filter(f::matches)
                        .map(i -> i.getId().toString())
                        .collect(Collectors.toSet());
        BigDecimal result = share(trade.getReconciliationCost().add(correction), lines, f);
        for (var line : trades.items(trade)) {
            if (!keys.remove(line.key())) continue;
            if (line.cost() == null) return null;
            result = result.add(line.cost());
        }
        return keys.isEmpty() ? result : null;
    }

    // Split order-level cents proportionally using cumulative rounding in stable line-ID order.
    private BigDecimal share(BigDecimal total, List<OrderItem> lines, Filter f) {
        if (total == null) return ZERO;
        if (f.includesAllProducts()) return total;
        BigDecimal basis = lines.stream().map(OrderItem::getSubtotal).reduce(ZERO, BigDecimal::add);
        if (basis.signum() == 0) return ZERO;
        BigDecimal running = ZERO, previous = ZERO, sum = ZERO;
        for (var item : lines) {
            running = running.add(item.getSubtotal());
            BigDecimal allocated = total.multiply(running).divide(basis, 2, RoundingMode.HALF_UP);
            if (f.matches(item)) sum = sum.add(allocated.subtract(previous));
            previous = allocated;
        }
        return sum;
    }

    private BigDecimal ledgerTotal(Filter f, String type) {
        if (f.method() != null && !f.method().isBlank() && !"wallet".equals(f.method()))
            return ZERO;
        String hql =
                "select w from WalletTransaction w where w.transactionType=:type and"
                    + " w.createdAt>=:start and w.createdAt<:end"
                        + (f.userId() == null ? "" : " and w.userId=:owner")
                        + " order by w.id";
        if (f.includesAllProducts()) {
            var q =
                    db.createQuery(
                            hql.replace("select w from", "select coalesce(sum(w.amount),0) from")
                                    .replace(" order by w.id", ""),
                            BigDecimal.class);
            q.setParameter("type", type)
                    .setParameter("start", f.start().atStartOfDay())
                    .setParameter("end", f.end().plusDays(1).atStartOfDay());
            if (f.userId() != null) q.setParameter("owner", f.userId());
            return q.getSingleResult();
        }
        var q =
                db.createQuery(hql, WalletTransaction.class)
                        .setParameter("type", type)
                        .setParameter("start", f.start().atStartOfDay())
                        .setParameter("end", f.end().plusDays(1).atStartOfDay());
        if (f.userId() != null) q.setParameter("owner", f.userId());
        BigDecimal result = ZERO;
        for (int offset = 0; ; offset += 250) {
            var rows = q.setFirstResult(offset).setMaxResults(250).getResultList();
            if (rows.isEmpty()) break;
            var lines =
                    db
                            .createQuery(
                                    "select i from OrderItem i where i.orderId in :ids order by"
                                        + " i.id",
                                    OrderItem.class)
                            .setParameter(
                                    "ids",
                                    rows.stream()
                                            .map(WalletTransaction::getBusinessOrderId)
                                            .toList())
                            .getResultList()
                            .stream()
                            .collect(Collectors.groupingBy(OrderItem::getOrderId));
            for (var row : rows)
                result =
                        result.add(
                                share(
                                        row.getAmount(),
                                        lines.getOrDefault(row.getBusinessOrderId(), List.of()),
                                        f));
            db.clear();
            if (rows.size() < 250) break;
        }
        return result;
    }

    public record Entry(UUID orderId, String tradeNo, BigDecimal amount) {}

    public record Statement(
            LocalDate start, LocalDate end, String paymentMethod, List<Entry> entries) {}

    public Map<String, Object> reconcile(Statement s) {
        period(s.start(), s.end());
        if (!Set.of("alipay", "wechat").contains(Objects.toString(s.paymentMethod(), ""))
                || s.entries() == null
                || s.entries().size() > 2000) throw bad("请选择易支付渠道，每次核对最多2000笔");
        var orders =
                db.createQuery(
                                "select o from Order o where o.paymentMethod=:m and"
                                    + " o.paidAt>=:start and o.paidAt<:end order by o.id",
                                Order.class)
                        .setParameter("m", s.paymentMethod())
                        .setParameter("start", s.start().atStartOfDay())
                        .setParameter("end", s.end().plusDays(1).atStartOfDay())
                        .setMaxResults(2001)
                        .getResultList();
        if (orders.size() > 2000) throw bad("本期记录超过2000笔，请缩短日期范围");
        Map<UUID, Order> remaining =
                orders.stream().collect(Collectors.toMap(Order::getId, o -> o));
        var differences = new ArrayList<Map<String, Object>>();
        Set<UUID> seen = new HashSet<>();
        Set<String> references = new HashSet<>();
        int matches = 0;
        for (var entry : s.entries()) {
            if (entry == null
                    || entry.orderId() == null
                    || entry.tradeNo() == null
                    || entry.tradeNo().isBlank()
                    || !WalletConfigService.validMoney(entry.amount())
                    || !seen.add(entry.orderId())
                    || !references.add(entry.tradeNo())) throw bad("平台账单含无效金额、空字段或重复交易");
            var order = remaining.remove(entry.orderId());
            String status =
                    order == null
                            ? "PLATFORM_ONLY"
                            : !entry.tradeNo().equals(order.getEpayTradeNo())
                                    ? "REFERENCE_MISMATCH"
                                    : entry.amount().compareTo(order.getActualAmount()) != 0
                                            ? "AMOUNT_MISMATCH"
                                            : null;
            if (status == null) matches++;
            else
                differences.add(
                        difference(
                                entry.orderId(),
                                status,
                                order == null ? null : order.getActualAmount(),
                                entry.amount()));
        }
        for (var order : remaining.values())
            differences.add(difference(order.getId(), "STORE_ONLY", order.getActualAmount(), null));
        return Map.of("matched_count", matches, "differences", differences);
    }

    private Map<String, Object> difference(
            UUID id, String status, BigDecimal expected, BigDecimal statement) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("order_id", id);
        row.put("status", status);
        row.put("expected_amount", expected);
        row.put("statement_amount", statement);
        return row;
    }
}
