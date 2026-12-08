package com.airecharge.recharge;

import static com.airecharge.recharge.FulfillmentCatalog.*;

import com.airecharge.constant.*;
import com.airecharge.entity.*;
import com.airecharge.repository.*;

import lombok.RequiredArgsConstructor;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.util.*;

@Service
@RequiredArgsConstructor
public class RechargeWorkflow {
    private final RechargeTasks tasks;
    private final TaskLogs logs;
    private final OrderRepository orders;
    private final CardKeyRepository cards;
    private final NotificationService notifications;
    private final TokenCipher cipher;
    private final MockRechargeProvider mock;

    @Value("${recharge.enabled:false}")
    private boolean enabled;

    /**
     * The caller holds the order write lock. One unit of quantity owns one task and at most one
     * reserved key.
     */
    public boolean prepare(Order order, List<OrderItem> items) {
        if (items.stream().allMatch(OrderItem::usesCdkDelivery)) return true;
        if (!enabled || order.getStatus() != OrderStatus.PAID) return false;
        var existing = tasks.findByOrderIdOrderByCreatedAtAsc(order.getId());
        Map<UUID, Map<Integer, RechargeTask>> byLine = new HashMap<>();
        for (var task : existing)
            byLine.computeIfAbsent(task.getOrderItemId(), k -> new HashMap<>())
                    .put(task.getUnitNo(), task);
        boolean completed = true;
        for (OrderItem line : items) {
            if (line.usesCdkDelivery()) continue;
            for (int unit = 1; unit <= line.getQuantity(); unit++) {
                var task = byLine.getOrDefault(line.getId(), Map.of()).get(unit);
                if (task == null) task = create(order, line, unit);
                if (!"COMPLETED".equals(task.getStatus())) completed = false;
            }
        }
        return completed;
    }

    private RechargeTask create(Order order, OrderItem line, int unit) {
        var t = new RechargeTask();
        t.setOrderId(order.getId());
        t.setOrderItemId(line.getId());
        t.setUserId(order.getUserId());
        t.setUnitNo(unit);
        t.setProductId(line.getProductId());
        t.setSpecId(line.getSpecId());
        t.setProductTitle(line.getProductTitle());
        t.setSpecName(line.getSpecName());
        t.setMode(line.getFulfillmentMode());
        t.setPlan(line.getUpstreamPlan());
        t.setProviderCode(line.getProviderCode());
        t.setRequestKey(UUID.randomUUID().toString());
        tasks.save(t);
        if (MANUAL.equals(t.getMode())) change(t, "MANUAL_REVIEW", "等待人工交付", null);
        else if (!AUTO.equals(t.getMode()) || t.getUserId() == null || t.getProviderCode() == null)
            change(t, "MANUAL_REVIEW", "配置缺失，请核对订单", null);
        else reserve(t);
        return t;
    }

    private void reserve(RechargeTask t) {
        var available = cards.lockRechargeKey(t.getProductId(), t.getSpecId(), t.getProviderCode());
        if (available.isEmpty()) {
            change(t, "MANUAL_REVIEW", "库存不足", null);
            return;
        }
        var card = available.getFirst();
        card.setOrderId(t.getOrderId());
        card.setOrderItemId(t.getOrderItemId());
        card.setStatus(CardKeyStatus.LOCKED);
        t.setCardId(card.getId());
        change(t, "WAIT_AUTHORIZATION", null, null);
    }

    @Transactional
    public void authorize(UUID id, UUID user) {
        var t =
                tasks.lock(id)
                        .filter(v -> user != null && user.equals(v.getUserId()))
                        .orElseThrow(() -> bad("任务不存在"));
        if (!enabled || !"MOCK".equals(t.getProviderCode()) || !cipher.ready())
            throw bad("模拟授权暂不可用");
        if (!"WAIT_AUTHORIZATION".equals(t.getStatus())) throw bad("当前状态无需授权");
        t.setAuthorizationAttempt(t.getAuthorizationAttempt() + 1);
        t.setQualificationState("UNCHECKED");
        t.setEligibilityChecks(null);
        t.setMaskedAccount(null);
        change(t, "CHECKING", null, user);
        t.setNextPoll(LocalDateTime.now());
    }

    @Transactional
    public void confirmMockVerification(UUID id, UUID user) {
        var t =
                tasks.lock(id)
                        .filter(v -> user != null && user.equals(v.getUserId()))
                        .orElseThrow(() -> bad("任务不存在"));
        if (!enabled
                || !"MOCK".equals(t.getProviderCode())
                || !"VERIFYING".equals(t.getStatus())
                || !t.isSubmissionStarted()
                || t.getVerificationExpiresAt() == null
                || !t.getVerificationExpiresAt().isAfter(Instant.now())) throw bad("当前任务无法接受模拟验证");
        mock.confirmVerification(t.getRequestKey());
        log(t, "用户完成模拟验证，等待供应商查单", user);
        t.setNextPoll(LocalDateTime.now());
    }

    /**
     * Called by the wallet transaction after locking the paid order and before posting its refund.
     */
    @Transactional
    public void cancelForRefund(Order order, UUID actor) {
        if (order.getStatus() != OrderStatus.PAID || actor == null) throw bad("订单无法退款");
        var locked = tasks.lockOrderTasks(order.getId());
        Map<UUID, RechargeTask> reservations = new HashMap<>();
        for (var t : locked) {
            if ("COMPLETED".equals(t.getStatus()) || "paid".equals(t.getUpstreamPaymentState()))
                throw bad("已交付或上游已付款，请先处理售后");
            if (t.isSubmissionStarted()) {
                if (!"FAILED".equals(t.getStatus())
                        || !"unpaid".equals(t.getUpstreamPaymentState()))
                    throw bad("须等待上游明确未扣款并释放卡密");
                // FAILED can only be reached from a matching terminal, unpaid, unused response.
            } else if (t.getCardId() != null) reservations.put(t.getCardId(), t);
        }
        // Unexpected legacy or manually-assigned stock needs a separate investigation.
        var assigned = cards.findByOrderId(order.getId());
        if (assigned.size() != reservations.size()) throw bad("库存与履约记录不一致，请核实后退款");
        for (var assignedKey : assigned) {
            var key = cards.lockKey(assignedKey.getId()).orElseThrow();
            var t = reservations.get(key.getId());
            if (t == null
                    || !t.getOrderItemId().equals(key.getOrderItemId())
                    || !"MOCK".equals(t.getProviderCode())
                    || !Objects.equals(t.getProviderCode(), key.getProviderCode())
                    || !Set.of(CardKeyStatus.LOCKED, CardKeyStatus.REVIEW)
                            .contains(key.getStatus())) throw bad("存在未核实的库存，请先处理售后");
            var stock = mock.batch(List.of(key.getContent()), 10).getFirst();
            if (!stock.available() || !"unused".equals(stock.state())) throw bad("供应商未确认卡密可用");
            key.setStatus(CardKeyStatus.AVAILABLE);
            key.setOrderId(null);
            key.setOrderItemId(null);
        }
        for (var t : locked) change(t, "CLOSED", "余额订单退款", actor);
    }

    @Transactional
    public void review(UUID id, String action, String reason, UUID actor) {
        if (reason == null || reason.isBlank() || reason.length() > 180)
            throw bad("请填写 1 至 180 字的核实说明");
        // Acquire order before task to match final delivery lock ordering.
        var orderId = tasks.orderFor(id).orElseThrow(() -> bad("任务不存在"));
        var order = orders.findByIdForUpdate(orderId).orElseThrow();
        var t = tasks.lock(id).orElseThrow();
        if (order.getStatus() != OrderStatus.PAID) throw bad("订单非待履约状态");
        switch (action == null ? "" : action) {
            case "COMPLETE_MANUAL" -> {
                if (!MANUAL.equals(t.getMode()) || !"MANUAL_REVIEW".equals(t.getStatus()))
                    throw bad("仅人工商品可以确认交付");
                t.setEntitlementState("manually_confirmed");
                change(t, "COMPLETED", null, actor);
                order.setFulfillmentCheckAt(LocalDateTime.now());
            }
            case "RESTOCK" -> {
                if (!"MANUAL_REVIEW".equals(t.getStatus())
                        || t.isSubmissionStarted()
                        || t.getCardId() != null
                        || !AUTO.equals(t.getMode())
                        || t.getProviderCode() == null) throw bad("无法重新分配库存");
                reserve(t);
            }
            case "RESUME_QUERY", "RELEASE" -> {
                if (!t.isSubmissionStarted()
                        || t.getCardId() == null
                        || !"MANUAL_REVIEW".equals(t.getStatus())) throw bad("需核实已有上游任务");
                // Only a matching upstream terminal response can release the key.
                change(t, "PROCESSING", null, actor);
                t.setNextPoll(LocalDateTime.now());
            }
            default -> throw bad("未知核实操作");
        }
        log(t, action + " · " + reason.trim(), actor);
    }

    void apply(RechargeTask t, ProviderResult r, int interval, boolean queriedByToken) {
        t.setRequestId(r.requestId());
        // A CDK lookup may refer to an unrelated historical task. Only accept a bound task
        // identity.
        String expected = t.getUpstreamId();
        if (expected == null && "MOCK".equals(t.getProviderCode())) expected = t.getRequestKey();
        if (expected == null
                || (r.upstreamId() == null ? !queriedByToken : !expected.equals(r.upstreamId()))) {
            quarantine(t, "未确认原任务身份");
            return;
        }
        t.setUpstreamId(expected);
        if ("paid".equals(t.getUpstreamPaymentState()) && !"paid".equals(r.payment())) {
            quarantine(t, "上游扣款状态发生冲突");
            return;
        }
        t.setUpstreamPaymentState(r.payment());
        t.setEntitlementState(r.entitlement());
        t.setProgress(r.progress());
        t.setVerificationExpiresAt(r.verificationExpires());
        t.setSealedVerification(cipher.seal(r.verificationUrl(), t.getRequestKey() + "/verify"));
        String state = r.taskState();
        var card = cards.lockKey(t.getCardId()).orElseThrow();
        if (!t.getOrderId().equals(card.getOrderId())
                || !t.getOrderItemId().equals(card.getOrderItemId())) throw bad("库存归属不匹配");
        switch (state) {
            case "COMPLETED" -> {
                card.setStatus(CardKeyStatus.USED);
                card.setSoldAt(LocalDateTime.now());
            }
            case "FAILED" -> {
                if (!r.releasable()) throw bad("库存尚不可释放");
                card.setStatus(CardKeyStatus.AVAILABLE);
                card.setOrderId(null);
                card.setOrderItemId(null);
            }
            case "MANUAL_REVIEW" -> card.setStatus(CardKeyStatus.REVIEW);
            default -> card.setStatus(CardKeyStatus.PROCESSING);
        }
        t.setRetryCount(0);
        change(t, state, r.reason(), null);
        if (Set.of("PROCESSING", "VERIFYING", "ENTITLEMENT_PENDING").contains(state))
            t.setNextPoll(LocalDateTime.now().plusSeconds(interval));
    }

    void quarantine(RechargeTask task, String reason) {
        // Manual review may resume reads only; it does not authorize resubmission.
        task.setSubmissionRateLimited(false);
        if (task.getCardId() != null)
            cards.lockKey(task.getCardId())
                    .filter(c -> task.getOrderId().equals(c.getOrderId()))
                    .ifPresent(c -> c.setStatus(CardKeyStatus.REVIEW));
        change(task, "MANUAL_REVIEW", reason, null);
    }

    void change(RechargeTask task, String status, String reason, UUID actor) {
        boolean changed = !Objects.equals(task.getStatus(), status);
        task.setStatus(status);
        task.setFailureMessage(reason);
        task.setNextPoll(null);
        if ("COMPLETED".equals(status)) task.setCompletedAt(LocalDateTime.now());
        if (!changed) return;
        log(task, reason, actor);
        String message =
                switch (status) {
                    case "WAIT_AUTHORIZATION" -> "商品已准备，请登录订单中心进行授权。";
                    case "VERIFYING" -> "请登录订单中心查看人工验证要求和有效期。";
                    case "COMPLETED" -> "订单商品已经交付。";
                    case "FAILED", "MANUAL_REVIEW" -> "商品履约需处理，请登录订单中心查看详情。";
                    default -> null;
                };
        if (message != null) {
            var order = orders.findById(task.getOrderId()).orElseThrow();
            String prefix = "MOCK".equals(task.getProviderCode()) ? "【模拟履约】" : "";
            notifications.enqueue(
                    "task:" + task.getId() + ":" + status,
                    order.getEmail(),
                    prefix + "商品履约通知",
                    prefix + message + " 订单号 " + order.getId());
        }
    }

    void log(RechargeTask t, String detail, UUID actor) {
        var entry = new TaskLog();
        entry.setTaskId(t.getId());
        entry.setStatus(t.getStatus());
        entry.setActorId(actor);
        entry.setRequestId(t.getRequestId());
        entry.setDetail(detail);
        logs.save(entry);
    }
}
