package com.airecharge.recharge;

import static com.airecharge.recharge.FulfillmentCatalog.bad;

import com.airecharge.constant.CardKeyStatus;
import com.airecharge.entity.CardKey;
import com.airecharge.repository.CardKeyRepository;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;

@Service
@RequiredArgsConstructor
public class ProviderService {
    private final List<RechargeProvider> adapters;
    private final ProviderConfigs configs;
    private final CardKeyRepository cards;
    private final TokenCipher cipher;

    RechargeProvider adapter(String code) {
        return adapters.stream()
                .filter(p -> p.code().equals(code))
                .findFirst()
                .orElseThrow(() -> bad("未知供应商"));
    }

    public List<Map<String, Object>> list() {
        return adapters.stream()
                .map(p -> view(configs.findById(p.code()).orElseGet(() -> defaults(p.code()))))
                .toList();
    }

    private ProviderConfig defaults(String code) {
        adapter(code);
        var cfg = new ProviderConfig();
        cfg.setCode(code);
        return cfg;
    }

    private Map<String, Object> view(ProviderConfig c) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("code", c.getCode());
        map.put("name", "MOCK".equals(c.getCode()) ? "模拟供应商" : "AI Club");
        map.put("enabled", c.isEnabled());
        map.put("poll_seconds", c.getPollSeconds());
        map.put("timeout_seconds", c.getTimeoutSeconds());
        map.put("concurrency", c.getConcurrency());
        map.put("last_checked_at", c.getLastCheckedAt());
        map.put("base_url", "AI_CLUB".equals(c.getCode()) ? AiClubRechargeProvider.BASE : null);
        map.put("preflight_timeout_seconds", 120);
        map.put("supports_redemption", "MOCK".equals(c.getCode()));
        return map;
    }

    public record Settings(boolean enabled, int pollSeconds, int timeoutSeconds, int concurrency) {}

    @Transactional
    public void configure(String code, Settings input) {
        if (input.pollSeconds() < 5
                || input.pollSeconds() > 15
                || input.timeoutSeconds() < 1
                || input.timeoutSeconds() > 120
                || input.concurrency() < 1
                || input.concurrency() > 16) throw bad("轮询 5～15 秒，超时 1～120 秒，并发 1～16");
        if ("MOCK".equals(code) && input.enabled() && !cipher.ready())
            throw bad("请先配置 RECHARGE_TOKEN_KEY");
        var cfg = configs.lock(code).orElseGet(() -> defaults(code));
        cfg.setEnabled(input.enabled());
        cfg.setTimeoutSeconds(input.timeoutSeconds());
        cfg.setPollSeconds(input.pollSeconds());
        cfg.setConcurrency(input.concurrency());
        configs.save(cfg);
    }

    ProviderConfig lockEnabled(String code) {
        return configs.lock(code)
                .filter(ProviderConfig::isEnabled)
                .orElseThrow(() -> bad("供应商未启用"));
    }

    private void allowedNow(ProviderConfig c) {
        if (c.getRetryAfter() != null && c.getRetryAfter().isAfter(LocalDateTime.now()))
            throw bad("供应商限流，请稍后再试");
    }

    static void backoff(ProviderConfig c, RechargeProvider.Failure ex) {
        if (ex.retryAfter > 0) c.setRetryAfter(LocalDateTime.now().plusSeconds(ex.retryAfter));
    }

    @Transactional(noRollbackFor = ProviderReadFailure.class)
    public void test(String code) {
        var c = lockEnabled(code);
        allowedNow(c);
        try {
            adapter(code).batch(List.of("TEST-CODE-0001"), c.getTimeoutSeconds());
            c.setLastCheckedAt(LocalDateTime.now());
        } catch (RechargeProvider.Failure ex) {
            backoff(c, ex);
            throw new ProviderReadFailure(ex);
        }
    }

    public List<Map<String, Object>> inventory(
            String provider, UUID product, UUID spec, CardKeyStatus status, int page, int size) {
        if (page < 1 || size < 1 || size > 100) throw bad("分页范围无效");
        var limit =
                org.springframework.data.domain.PageRequest.of(
                        page - 1,
                        size,
                        org.springframework.data.domain.Sort.by("createdAt")
                                .descending()
                                .and(org.springframework.data.domain.Sort.by("id")));
        return cards
                .findAll(
                        (root, query, cb) -> {
                            List<jakarta.persistence.criteria.Predicate> filters =
                                    new ArrayList<>();
                            filters.add(cb.isNotNull(root.get("providerCode")));
                            if (provider != null)
                                filters.add(cb.equal(root.get("providerCode"), provider));
                            if (product != null)
                                filters.add(cb.equal(root.get("productId"), product));
                            if (spec != null) filters.add(cb.equal(root.get("specId"), spec));
                            if (status != null) filters.add(cb.equal(root.get("status"), status));
                            return cb.and(
                                    filters.toArray(jakarta.persistence.criteria.Predicate[]::new));
                        },
                        limit)
                .stream()
                .map(
                        k -> {
                            Map<String, Object> m = new LinkedHashMap<>();
                            m.put("id", k.getId());
                            m.put("provider_code", k.getProviderCode());
                            m.put("product_id", k.getProductId());
                            m.put("spec_id", k.getSpecId());
                            m.put("card_mask", "••••");
                            m.put("status", k.getStatus());
                            m.put("order_id", k.getOrderId());
                            return m;
                        })
                .toList();
    }

    @Transactional(noRollbackFor = ProviderReadFailure.class)
    public List<Map<String, Object>> reconcile(String code, List<UUID> ids) {
        if (ids == null
                || ids.isEmpty()
                || ids.size() > 50
                || ids.stream().anyMatch(Objects::isNull)
                || new HashSet<>(ids).size() != ids.size()) throw bad("请选择 1 至 50 张不同的库存卡");
        var cfg = lockEnabled(code);
        allowedNow(cfg);
        List<CardKey> keys =
                ids.stream()
                        .sorted()
                        .map(
                                id ->
                                        cards.lockKey(id)
                                                .filter(k -> code.equals(k.getProviderCode()))
                                                .orElseThrow(() -> bad("库存与供应商不符")))
                        .toList();
        List<RechargeProvider.Stock> upstream;
        try {
            upstream =
                    adapter(code)
                            .batch(
                                    keys.stream().map(CardKey::getContent).toList(),
                                    cfg.getTimeoutSeconds());
        } catch (RechargeProvider.Failure ex) {
            backoff(cfg, ex);
            throw new ProviderReadFailure(ex);
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (int i = 0; i < keys.size(); i++) {
            var k = keys.get(i);
            var stock = upstream.get(i);
            if (k.getStatus() == CardKeyStatus.AVAILABLE && !stock.available())
                k.setStatus(CardKeyStatus.REVIEW);
            result.add(
                    Map.of(
                            "card_id",
                            k.getId(),
                            "status",
                            k.getStatus().name(),
                            "upstream_status",
                            stock.state(),
                            "can_redeem",
                            stock.available()));
        }
        return result;
    }

    @Transactional(noRollbackFor = ProviderReadFailure.class)
    public Object inspect(String code, UUID cardId, boolean validate) {
        var c = lockEnabled(code);
        allowedNow(c);
        var k =
                cards.findById(cardId)
                        .filter(key -> code.equals(key.getProviderCode()))
                        .orElseThrow(() -> bad("库存与供应商不符"));
        var ctx = new RechargeProvider.Context("", k.getContent(), null, c.getTimeoutSeconds());
        try {
            if (validate) return adapter(code).validate(ctx);
            var r = adapter(code).lookup(ctx);
            return Map.of(
                    "status",
                    r.taskState(),
                    "payment_state",
                    r.payment(),
                    "entitlement_state",
                    r.entitlement(),
                    "cdk_status",
                    r.stock());
        } catch (RechargeProvider.Failure ex) {
            backoff(c, ex);
            throw new ProviderReadFailure(ex);
        }
    }

    private static class ProviderReadFailure extends com.airecharge.exception.BusinessException {
        ProviderReadFailure(RechargeProvider.Failure ex) {
            super(
                    com.airecharge.constant.ErrorCode.BAD_REQUEST,
                    "上游查询失败 " + ex.code + (ex.requestId == null ? "" : " · " + ex.requestId));
        }
    }
}
