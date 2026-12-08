package com.airecharge.recharge;

import com.airecharge.constant.ErrorCode;
import com.airecharge.entity.*;
import com.airecharge.exception.BusinessException;
import com.airecharge.repository.*;

import lombok.RequiredArgsConstructor;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.*;

@Service
@RequiredArgsConstructor
public class FulfillmentCatalog {
    public static final String CDK = "CDK_DELIVERY",
            AUTO = "AUTO_RECHARGE",
            MANUAL = "MANUAL_DELIVERY";
    private final ProductSpecRepository specs;
    private final ProviderConfigs providers;
    private final CardKeyRepository cards;
    private final TokenCipher cipher;

    @Value("${payment.mock-enabled:false}")
    private boolean mockPayments;

    @Value("${recharge.enabled:false}")
    private boolean enabled;

    public static BusinessException bad(String text) {
        return new BusinessException(ErrorCode.BAD_REQUEST, text);
    }

    public void configure(FulfillmentFields fields, Map<String, Object> req) {
        if (req.containsKey("fulfillment_mode")) {
            String mode = option(req, "fulfillment_mode");
            if (mode != null && !Set.of(CDK, AUTO, MANUAL).contains(mode)) throw bad("未知交付方式");
            fields.setFulfillmentMode(mode);
        }
        if (req.containsKey("provider_code")) {
            String code = option(req, "provider_code");
            if (code != null && !Set.of("MOCK", "AI_CLUB").contains(code)) throw bad("未知供应商");
            fields.setProviderCode(code);
        }
        if (req.containsKey("upstream_product"))
            fields.setUpstreamProduct(option(req, "upstream_product"));
        if (req.containsKey("upstream_plan")) fields.setUpstreamPlan(option(req, "upstream_plan"));
    }

    private String option(Map<String, Object> req, String name) {
        if (req.get(name) == null || "".equals(req.get(name))) return null;
        if (!(req.get(name) instanceof String s)
                || s.isBlank()
                || s.length() > 80
                || s.chars().anyMatch(Character::isISOControl)) throw bad("无效的交付配置");
        return s;
    }

    public record Config(String mode, String provider, String product, String plan) {}

    public static Config resolve(Product product, ProductSpec spec) {
        String mode =
                first(
                        spec == null ? null : spec.getFulfillmentMode(),
                        first(product.getFulfillmentMode(), CDK));
        return new Config(
                mode,
                first(spec == null ? null : spec.getProviderCode(), product.getProviderCode()),
                first(
                        spec == null ? null : spec.getUpstreamProduct(),
                        product.getUpstreamProduct()),
                first(spec == null ? null : spec.getUpstreamPlan(), product.getUpstreamPlan()));
    }

    private static String first(String value, String fallback) {
        return value == null ? fallback : value;
    }

    public Config resolve(Product product, UUID specId) {
        return resolve(
                product,
                specId == null
                        ? null
                        : specs.findById(specId)
                                .filter(s -> s.getProductId().equals(product.getId()))
                                .orElseThrow(() -> bad("规格无效")));
    }

    public boolean requiresStock(Product product, UUID specId) {
        return !MANUAL.equals(resolve(product, specId).mode());
    }

    public long available(Product product, UUID specId) {
        var cfg = resolve(product, specId);
        if (MANUAL.equals(cfg.mode())) return Integer.MAX_VALUE;
        if (AUTO.equals(cfg.mode()) && cfg.provider() == null) return 0;
        return cards.availableFor(
                product.getId(), specId, AUTO.equals(cfg.mode()) ? cfg.provider() : null);
    }

    public void snapshot(OrderItem item, Product product, UUID userId, String paymentMethod) {
        Config cfg = resolve(product, item.getSpecId());
        if (!CDK.equals(cfg.mode()) && (!enabled || userId == null)) throw bad("该交付方式需要登录且已启用");
        if (AUTO.equals(cfg.mode())) {
            if (!"MOCK".equals(cfg.provider())) throw bad("真实供应商安全授权未开放");
            if (!(mockPayments
                    && ("mock".equals(paymentMethod)
                            || "balance".equalsIgnoreCase(paymentMethod)
                            || "wallet".equalsIgnoreCase(paymentMethod))))
                throw bad("模拟供应商仅支持测试支付");
            if (!cipher.ready()) throw bad("未配置查询凭证加密密钥");
            if (!providers.findById(cfg.provider()).filter(ProviderConfig::isEnabled).isPresent())
                throw bad("供应商未启用");
        }
        item.setFulfillmentMode(cfg.mode());
        item.setProviderCode(cfg.provider());
        item.setUpstreamProduct(cfg.product());
        item.setUpstreamPlan(cfg.plan());
    }
}
