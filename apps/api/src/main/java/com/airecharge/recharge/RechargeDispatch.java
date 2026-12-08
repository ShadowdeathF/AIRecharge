package com.airecharge.recharge;

import com.airecharge.constant.*;
import com.airecharge.repository.*;
import com.airecharge.service.DeliverService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.*;

@Service
@RequiredArgsConstructor
@Slf4j
public class RechargeDispatch {
    private final RechargeTasks tasks;
    private final RechargeWorkflow workflow;
    private final ProviderService providers;
    private final ProviderConfigs configs;
    private final CardKeyRepository cards;
    private final OrderRepository orders;
    private final DeliverService delivery;
    private final TokenCipher cipher;
    private final TransactionTemplate transactions;

    @Value("${recharge.enabled:false}")
    private boolean enabled;

    @Scheduled(
            initialDelayString = "${recharge.dispatch-initial-ms:2000}",
            fixedDelayString = "${recharge.dispatch-delay-ms:2000}")
    public void tick() {
        if (!enabled) return;
        for (var id : orders.readyForFulfillment(LocalDateTime.now(), PageRequest.of(0, 25))) {
            try {
                delivery.deliverOrders(Map.of("order_ids", List.of(id.toString())));
            } catch (RuntimeException ex) {
                log.warn("Order fulfillment deferred {} ({})", id, ex.getClass().getSimpleName());
            }
        }
        for (var id : tasks.due(LocalDateTime.now(), PageRequest.of(0, 50))) {
            try {
                advance(id);
            } catch (RuntimeException ex) {
                log.warn("Task deferred {} ({})", id, ex.getClass().getSimpleName());
            }
        }
    }

    public void advance(UUID id) {
        if (!enabled) return;
        // Persist intent before any submit. A crashed submitter resumes with a lookup against its
        // original request key.
        boolean submit = Boolean.TRUE.equals(transactions.execute(tx -> step(id, false)));
        if (submit) transactions.executeWithoutResult(tx -> step(id, true));
    }

    private boolean step(UUID id, boolean submit) {
        var t = tasks.lock(id).orElseThrow();
        var now = LocalDateTime.now();
        if (t.getNextPoll() == null || (!submit && t.getNextPoll().isAfter(now))) return false;
        if (orders.findById(t.getOrderId()).orElseThrow().getStatus() != OrderStatus.PAID) {
            workflow.quarantine(t, "商城付款状态已变化");
            return false;
        }
        var cfg = configs.lock(t.getProviderCode()).orElse(null);
        if (cfg == null || !cfg.isEnabled()) {
            t.setNextPoll(now.plusMinutes(1));
            return false;
        }
        if (cfg.getRetryAfter() != null && cfg.getRetryAfter().isAfter(now)) {
            t.setNextPoll(cfg.getRetryAfter());
            return false;
        }
        var card = cards.lockKey(t.getCardId()).orElseThrow();
        if (!t.getOrderId().equals(card.getOrderId())
                || !t.getOrderItemId().equals(card.getOrderItemId())) {
            workflow.quarantine(t, "库存归属不匹配");
            return false;
        }
        var provider = providers.adapter(cfg.getCode());
        var ctx =
                new RechargeProvider.Context(
                        t.getRequestKey(),
                        card.getContent(),
                        t.getPlan(),
                        cfg.getTimeoutSeconds(),
                        t.getAuthorizationAttempt());
        try {
            if (submit) {
                if (!"PROCESSING".equals(t.getStatus())
                        || !t.isSubmissionStarted()
                        || t.getUpstreamId() != null) return false;
                var accepted =
                        provider.redeem(
                                ctx,
                                cipher.open(
                                        t.getSealedPreflight(), t.getRequestKey() + "/preflight"));
                t.setSealedPreflight(null);
                t.setUpstreamId(accepted.upstreamId());
                t.setRequestId(accepted.requestId());
                t.setSealedResult(cipher.seal(accepted.resultToken(), t.getRequestKey()));
                t.setNextPoll(now.plusSeconds(cfg.getPollSeconds()));
                workflow.log(t, "上游已受理", null);
            } else if ("CHECKING".equals(t.getStatus())) {
                var check = provider.validate(ctx);
                if (!check.eligible()) {
                    workflow.quarantine(t, check.reason());
                    return false;
                }
                var pf = provider.preflight(ctx);
                t.setRequestId(pf.requestId());
                t.setMaskedAccount(pf.maskedAccount());
                t.setEligibilityChecks(pf.checks());
                if (!pf.eligible()) {
                    t.setQualificationState("INELIGIBLE");
                    if (Set.of(
                                    "credentials_expired",
                                    "email_verification_required",
                                    "account_not_personal",
                                    "account_restricted",
                                    "account_in_use")
                            .contains(pf.reason()))
                        workflow.change(t, "WAIT_AUTHORIZATION", pf.reason(), null);
                    else workflow.quarantine(t, pf.reason());
                } else {
                    t.setQualificationState("ELIGIBLE");
                    t.setSealedPreflight(
                            cipher.seal(pf.ticket(), t.getRequestKey() + "/preflight"));
                    t.setPreflightExpires(
                            LocalDateTime.ofInstant(
                                    pf.expires(), java.time.ZoneId.systemDefault()));
                    workflow.change(t, "QUEUED", null, null);
                    t.setNextPoll(now);
                }
            } else if ("QUEUED".equals(t.getStatus()) && !t.isSubmissionStarted()) {
                if (t.getPreflightExpires() == null || !t.getPreflightExpires().isAfter(now)) {
                    workflow.change(t, "CHECKING", "预检已过期", null);
                    t.setNextPoll(now);
                    return false;
                }
                if (tasks.inFlight(cfg.getCode()) >= cfg.getConcurrency()) {
                    t.setNextPoll(now.plusSeconds(cfg.getPollSeconds()));
                    return false;
                }
                t.setSubmissionStarted(true);
                card.setStatus(CardKeyStatus.PROCESSING);
                workflow.change(t, "PROCESSING", null, null);
                t.setNextPoll(now.plusSeconds(cfg.getTimeoutSeconds() + 15));
                return true;
            } else if (t.isSubmissionRateLimited()) {
                var checked = provider.checkRateLimitedSubmission(ctx);
                t.setSubmissionRateLimited(false);
                if (checked instanceof RechargeProvider.SubmissionCheck.Found found) {
                    workflow.apply(t, found.result(), cfg.getPollSeconds(), false);
                } else if (checked
                                == RechargeProvider.SubmissionCheck.Absent
                                        .CONFIRMED_UNACCEPTED_UNPAID_AND_UNUSED
                        && t.getUpstreamId() == null
                        && t.getSealedResult() == null
                        && !"active".equals(t.getEntitlementState())
                        && !"paid".equals(t.getUpstreamPaymentState())) {
                    t.setSubmissionStarted(false);
                    t.setRetryCount(0);
                    card.setStatus(CardKeyStatus.LOCKED);
                    boolean ticketValid =
                            t.getSealedPreflight() != null
                                    && t.getPreflightExpires() != null
                                    && t.getPreflightExpires().isAfter(now);
                    if (!ticketValid) t.setSealedPreflight(null);
                    workflow.change(t, ticketValid ? "QUEUED" : "CHECKING", null, null);
                    workflow.log(t, "已核实原请求未受理、未扣款且库存可用，保留原请求键", null);
                    t.setNextPoll(now);
                } else workflow.quarantine(t, "提交记录不一致，请人工核实");
            } else if (t.isSubmissionStarted()) {
                String token = cipher.open(t.getSealedResult(), t.getRequestKey());
                var view = token == null ? provider.lookup(ctx) : provider.result(ctx, token);
                workflow.apply(t, view, cfg.getPollSeconds(), token != null);
            } else workflow.quarantine(t, "任务缺少受理记录");
        } catch (RechargeProvider.Failure ex) {
            t.setRequestId(ex.requestId);
            t.setRetryCount(t.getRetryCount() + 1);
            ProviderService.backoff(cfg, ex);
            if (submit && ex instanceof RechargeProvider.RateLimited)
                t.setSubmissionRateLimited(true);
            if (submit && Set.of("invalid_preflight", "preflight_expired").contains(ex.code)) {
                t.setSubmissionStarted(false);
                t.setSealedPreflight(null);
                card.setStatus(CardKeyStatus.LOCKED);
                workflow.change(t, "CHECKING", ex.code, null);
                t.setNextPoll(now.plusSeconds(cfg.getPollSeconds()));
            } else if ("invalid_result_token".equals(ex.code) && t.getSealedResult() != null) {
                t.setSealedResult(null);
                t.setNextPoll(now.plusSeconds(cfg.getPollSeconds()));
            } else if (ex.transientFailure && (ex.retryAfter > 0 || t.getRetryCount() <= 8)) {
                long delay =
                        ex.retryAfter > 0
                                ? ex.retryAfter
                                : Math.min(
                                        300L,
                                        (long) cfg.getPollSeconds()
                                                << Math.min(t.getRetryCount(), 5));
                t.setNextPoll(now.plusSeconds(delay));
                workflow.log(t, ex.code, null);
            } else workflow.quarantine(t, ex.code);
        }
        return false;
    }
}
