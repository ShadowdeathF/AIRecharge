package com.airecharge.recharge;

import static com.airecharge.recharge.FulfillmentCatalog.bad;

import com.airecharge.annotation.LogOperation;
import com.airecharge.common.ApiResponse;
import com.airecharge.context.RequestContext;
import com.airecharge.entity.Order;
import com.airecharge.repository.OrderRepository;

import lombok.RequiredArgsConstructor;

import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.*;
import java.util.*;

@RestController
@RequiredArgsConstructor
public class RechargeApi {
    private final RechargeTasks tasks;
    private final TaskLogs logs;
    private final RechargeWorkflow workflow;
    private final ProviderService providers;
    private final TokenCipher cipher;
    private final OrderRepository orders;

    @GetMapping("/user/recharge-tasks")
    public ApiResponse<?> mine(
            @RequestParam(required = false) String status,
            @RequestParam(name = "order_id", required = false) UUID order,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(name = "page_size", defaultValue = "100") int size) {
        var results = tasks.mine(RequestContext.getUserId(), order, status, limit(page, size));
        return ApiResponse.success(com.airecharge.common.PageResult.of(results, results.map(this::view).getContent()));
    }

    @PostMapping("/user/recharge-tasks/{id}/authorize")
    public ApiResponse<?> authorize(
            @PathVariable UUID id, jakarta.servlet.http.HttpServletRequest request) {
        if (request.getContentLengthLong() > 0 || request.getHeader("Transfer-Encoding") != null)
            throw bad("本接口仅接受无凭证的模拟授权");
        workflow.authorize(id, RequestContext.getUserId());
        return ApiResponse.success();
    }

    @PostMapping("/user/recharge-tasks/{id}/mock-verify")
    public ApiResponse<?> verify(
            @PathVariable UUID id, jakarta.servlet.http.HttpServletRequest request) {
        if (request.getContentLengthLong() > 0 || request.getHeader("Transfer-Encoding") != null)
            throw bad("模拟验证无需提交任何凭证");
        workflow.confirmMockVerification(id, RequestContext.getUserId());
        return ApiResponse.success();
    }

    @GetMapping("/admin/recharge/tasks")
    public ApiResponse<?> search(
            @RequestParam(required = false) String status,
            @RequestParam(name = "order_id", required = false) UUID order,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(name = "page_size", defaultValue = "100") int size) {
        var results = tasks.search(status, order, limit(page, size));
        return ApiResponse.success(com.airecharge.common.PageResult.of(results, results.map(this::view).getContent()));
    }

    private PageRequest limit(int page, int size) {
        if (page < 1 || size < 1 || size > 100) throw bad("分页范围无效");
        return PageRequest.of(page - 1, size);
    }

    private Map<String, Object> view(RechargeTask t) {
        Map<String, Object> m = new LinkedHashMap<>();
        Order order = orders.findById(t.getOrderId()).orElseThrow();
        m.put("id", t.getId());
        m.put("order_id", t.getOrderId());
        m.put("user_id", t.getUserId());
        m.put("product_title", t.getProductTitle());
        m.put("spec_name", t.getSpecName());
        m.put("unit_no", t.getUnitNo());
        m.put("fulfillment_mode", t.getMode());
        m.put("provider_code", t.getProviderCode());
        m.put("is_mock", "MOCK".equals(t.getProviderCode()));
        m.put("status", t.getStatus());
        m.put("payment_state", order.paymentState());
        m.put("upstream_payment_state", t.getUpstreamPaymentState());
        m.put("upstream_task_id", t.getUpstreamId());
        m.put("entitlement_state", t.getEntitlementState());
        m.put("qualification_state", t.getQualificationState());
        m.put("eligibility_checks", t.getEligibilityChecks());
        m.put("card_mask", t.getCardId() == null ? null : "••••");
        m.put("account_email", t.getMaskedAccount());
        m.put("progress", t.getProgress());
        m.put("failure_message", t.getFailureMessage());
        m.put(
                "verification_url",
                "VERIFYING".equals(t.getStatus())
                                && t.getVerificationExpiresAt() != null
                                && t.getVerificationExpiresAt().isAfter(Instant.now())
                        ? cipher.open(t.getSealedVerification(), t.getRequestKey() + "/verify")
                        : null);
        m.put("verification_expires_at", t.getVerificationExpiresAt());
        m.put("created_at", t.getCreatedAt());
        m.put("completed_at", t.getCompletedAt());
        return m;
    }

    @GetMapping("/admin/recharge/stats")
    public ApiResponse<?> stats() {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (Object[] row : tasks.counts()) counts.put((String) row[0], (Long) row[1]);
        counts.put("today", tasks.countByCreatedAtGreaterThanEqual(LocalDate.now().atStartOfDay()));
        return ApiResponse.success(counts);
    }

    @GetMapping("/admin/recharge/tasks/{id}/logs")
    public ApiResponse<?> logs(@PathVariable UUID id) {
        return ApiResponse.success(logs.findTop100ByTaskIdOrderByCreatedAtDesc(id));
    }

    @PostMapping("/admin/recharge/tasks/{id}/query")
    @Transactional
    public ApiResponse<?> query(@PathVariable UUID id) {
        var t = tasks.lock(id).orElseThrow(() -> bad("任务不存在"));
        if (!t.isSubmissionStarted()
                || !Set.of("PROCESSING", "VERIFYING", "ENTITLEMENT_PENDING")
                        .contains(t.getStatus())) throw bad("当前状态不能调度查单，请查看日志或人工核实");
        // Preserve the existing deadline, including provider backoff.
        if (t.getNextPoll() == null) t.setNextPoll(LocalDateTime.now());
        workflow.log(t, "管理员请求查询原任务", RequestContext.getUserId());
        return ApiResponse.success(view(t));
    }

    public record Review(String action, String reason) {}

    @PostMapping("/admin/recharge/tasks/{id}/review")
    public ApiResponse<?> review(@PathVariable UUID id, @RequestBody Review input) {
        workflow.review(id, input.action(), input.reason(), RequestContext.getUserId());
        return ApiResponse.success();
    }

    @GetMapping("/admin/recharge/providers")
    public ApiResponse<?> providers() {
        return ApiResponse.success(providers.list());
    }

    @PutMapping("/admin/recharge/providers/{code}")
    @LogOperation(action = "recharge.provider.update", targetType = "SUPPLIER")
    public ApiResponse<?> configure(
            @PathVariable String code, @RequestBody ProviderService.Settings input) {
        providers.configure(code, input);
        return ApiResponse.success();
    }

    @PostMapping("/admin/recharge/providers/{code}/test")
    public ApiResponse<?> test(@PathVariable String code) {
        providers.test(code);
        return ApiResponse.success();
    }

    @GetMapping("/admin/recharge/inventory")
    public ApiResponse<?> inventory(
            @RequestParam(name = "provider_code", required = false) String provider,
            @RequestParam(name = "product_id", required = false) UUID product,
            @RequestParam(name = "spec_id", required = false) UUID spec,
            @RequestParam(required = false) com.airecharge.constant.CardKeyStatus status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(name = "page_size", defaultValue = "50") int size) {
        return ApiResponse.success(
                providers.inventory(provider, product, spec, status, page, size));
    }

    public record Batch(String providerCode, List<UUID> cardIds) {}

    @PostMapping("/admin/recharge/reconcile")
    @LogOperation(action = "recharge.stock.reconcile", targetType = "STOCK")
    public ApiResponse<?> reconcile(@RequestBody Batch input) {
        return ApiResponse.success(providers.reconcile(input.providerCode(), input.cardIds()));
    }

    @PostMapping("/admin/recharge/providers/{code}/cards/{id}/validate")
    public ApiResponse<?> validate(@PathVariable String code, @PathVariable UUID id) {
        return ApiResponse.success(providers.inspect(code, id, true));
    }

    @PostMapping("/admin/recharge/providers/{code}/cards/{id}/lookup")
    public ApiResponse<?> lookup(@PathVariable String code, @PathVariable UUID id) {
        return ApiResponse.success(providers.inspect(code, id, false));
    }
}
