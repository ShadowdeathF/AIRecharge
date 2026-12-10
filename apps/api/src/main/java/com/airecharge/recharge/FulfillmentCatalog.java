package com.airecharge.recharge;

import com.airecharge.constant.ErrorCode;
import com.airecharge.entity.*;
import com.airecharge.exception.BusinessException;
import com.airecharge.repository.*;
import com.fasterxml.jackson.annotation.JsonInclude;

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

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record PurchaseAvailability(boolean available, boolean requiresLogin, List<String> paymentMethods, String reason) {
        boolean acceptsPayment(String method) {
            if (paymentMethods == null) return true;
            // Wallet aliases are case-insensitive; gateway codes such as "mock" are exact.
            if ("wallet".equalsIgnoreCase(method) || "balance".equalsIgnoreCase(method))
                method = method.toLowerCase(Locale.ROOT);
            return method != null && paymentMethods.contains(method);
        }
    }

    private static final List<String> TEST_PAYMENTS = List.of("mock", "wallet", "balance");

    public PurchaseAvailability purchaseAvailability(Config cfg) {
        boolean requiresLogin = !CDK.equals(cfg.mode());
        boolean auto = AUTO.equals(cfg.mode());
        String reason = null;
        if (requiresLogin && !enabled) reason = "该交付方式暂未开放";
        else if (auto) {
            if (!"MOCK".equals(cfg.provider())) reason = "此渠道暂未开放账号充值";
            else if (!mockPayments) reason = "当前环境未开放测试支付";
            else if (!cipher.ready() || !providers.findById(cfg.provider()).filter(ProviderConfig::isEnabled).isPresent())
                reason = "充值服务暂不可用";
        }
        return new PurchaseAvailability(reason == null, requiresLogin, auto ? TEST_PAYMENTS : null, reason);
    }

    public static PurchaseAvailability combinedAvailability(List<PurchaseAvailability> choices) {
        var offered = choices.stream().filter(PurchaseAvailability::available).toList();
        if (offered.isEmpty()) return new PurchaseAvailability(false, choices.stream().allMatch(PurchaseAvailability::requiresLogin),
                null, "当前各规格的交付服务均未开放");
        boolean requiresLogin = offered.stream().allMatch(PurchaseAvailability::requiresLogin);
        List<String> payments = offered.stream().anyMatch(choice -> choice.paymentMethods() == null) ? null
                : offered.stream().flatMap(choice -> choice.paymentMethods().stream()).distinct().toList();
        return new PurchaseAvailability(true, requiresLogin, payments, null);
    }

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
        return available(product, specId, resolve(product, specId));
    }

    public long available(Product product, UUID specId, Config cfg) {
        if (MANUAL.equals(cfg.mode())) return Integer.MAX_VALUE;
        if (AUTO.equals(cfg.mode()) && cfg.provider() == null) return 0;
        return cards.availableFor(
                product.getId(), specId, AUTO.equals(cfg.mode()) ? cfg.provider() : null);
    }

    public void snapshot(OrderItem item, Product product, UUID userId, String paymentMethod) {
        Config cfg = resolve(product, item.getSpecId());
        PurchaseAvailability availability = purchaseAvailability(cfg);
        if (!availability.available()) throw bad(availability.reason());
        if (availability.requiresLogin() && userId == null) throw bad("该交付方式需要登录");
        if (!availability.acceptsPayment(paymentMethod)) throw bad("模拟供应商仅支持测试支付");
        item.setFulfillmentMode(cfg.mode());
        item.setProviderCode(cfg.provider());
        item.setUpstreamProduct(cfg.product());
        item.setUpstreamPlan(cfg.plan());
    }
}
