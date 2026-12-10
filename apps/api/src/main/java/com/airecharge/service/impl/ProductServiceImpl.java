package com.airecharge.service.impl;

import com.airecharge.common.PageResult;
import com.airecharge.constant.CardKeyStatus;
import com.airecharge.constant.ErrorCode;
import com.airecharge.entity.Product;
import com.airecharge.entity.ProductSpec;
import com.airecharge.entity.WholesaleRule;
import com.airecharge.exception.BusinessException;
import com.airecharge.repository.CardKeyRepository;
import com.airecharge.repository.OrderItemRepository;
import com.airecharge.repository.ProductRepository;
import com.airecharge.repository.ProductSpecRepository;
import com.airecharge.repository.WholesaleRuleRepository;
import com.airecharge.recharge.FulfillmentCatalog;
import com.airecharge.service.ProductService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.*;

@Service
@RequiredArgsConstructor
public class ProductServiceImpl implements ProductService {

    private final FulfillmentCatalog fulfillment;
    private final ProductRepository productRepository;
    private final ProductSpecRepository productSpecRepository;
    private final WholesaleRuleRepository wholesaleRuleRepository;
    private final CardKeyRepository cardKeyRepository;
    private final OrderItemRepository orderItemRepository;
    private final com.airecharge.finance.CompanyPricingService companyPricingService;

    @Override
    public PageResult<?> listPublicProducts(UUID categoryId, String keyword, int page, int pageSize) {
        var pageable = PageRequest.of(page - 1, pageSize,
                Sort.by("sortOrder").ascending().and(Sort.by("createdAt").descending()));
        Page<Product> productPage;
        if (keyword != null && !keyword.isBlank()) {
            productPage = productRepository.findPublicProductsByKeyword(categoryId, "%" + keyword.toLowerCase() + "%", pageable);
        } else {
            productPage = productRepository.findPublicProducts(categoryId, pageable);
        }
        var list = productPage.getContent().stream().map(p -> personalized(p, toProductCard(p))).toList();
        return PageResult.of(productPage, list);
    }

    @Override
    public Map<String, Object> getProductDetail(UUID id) {
        Product product = productRepository.findById(id)
                .filter(p -> p.getIsDeleted() == 0 && p.isEnabled())
                .orElseThrow(() -> new BusinessException(ErrorCode.PRODUCT_NOT_FOUND, "商品不存在或已下架"));
        Map<String, Object> detail = toProductDetail(product);
        // 前台公开接口：多规格未启用时隐藏规格信息，防止泄露未启用的规格数据
        if (!product.isSpecEnabled()) {
            detail.put("specs", List.of());
        }
        return personalized(product, detail);
    }

    @Override
    public Map<String, Object> getAdminProductDetail(UUID id) {
        Product product = productRepository.findById(id)
                .filter(p -> p.getIsDeleted() == 0)
                .orElseThrow(() -> new BusinessException(ErrorCode.PRODUCT_NOT_FOUND, "商品不存在"));
        Map<String, Object> detail = toProductDetail(product);
        detail.put("is_enabled", product.isEnabled());
        detail.put("sort_order", product.getSortOrder());
        detail.put("low_stock_threshold", product.getLowStockThreshold());
        detail.put("created_at", product.getCreatedAt());
        detail.put("updated_at", product.getUpdatedAt());
        return detail;
    }

    @Override
    public PageResult<?> listAdminProducts(UUID categoryId, String keyword, Boolean isEnabled, int page, int pageSize) {
        var pageable = PageRequest.of(page - 1, pageSize, Sort.by("sortOrder").ascending());
        Page<Product> productPage;
        if (keyword != null && !keyword.isBlank()) {
            productPage = productRepository.findAdminProductsByKeyword(categoryId, "%" + keyword.toLowerCase() + "%", isEnabled, pageable);
        } else {
            productPage = productRepository.findAdminProducts(categoryId, isEnabled, pageable);
        }
        var list = productPage.getContent().stream().map(p -> {
            Map<String, Object> detail = toProductDetail(p);
            detail.put("is_enabled", p.isEnabled());
            detail.put("sort_order", p.getSortOrder());
            detail.put("low_stock_threshold", p.getLowStockThreshold());
            detail.put("sales_count", orderItemRepository.sumQuantityByProductId(p.getId()));
            detail.put("created_at", p.getCreatedAt());
            detail.put("updated_at", p.getUpdatedAt());
            return detail;
        }).toList();
        return PageResult.of(productPage, list);
    }

    @Override
    @Transactional
    public Map<String, Object> createProduct(Map<String, Object> req) {
        Product product = new Product();
        product.setTitle((String) req.get("title"));
        product.setDescription((String) req.get("description"));
        product.setDetailMd((String) req.get("detail_md"));
        product.setCoverUrl((String) req.get("cover_url"));
        product.setBasePrice(new BigDecimal(req.get("base_price").toString()));
        if (req.containsKey("currency")) product.setCurrency((String) req.get("currency"));
        if (req.containsKey("delivery_type")) product.setDeliveryType((String) req.get("delivery_type"));
        product.setCategoryId(UUID.fromString((String) req.get("category_id")));
        if (req.containsKey("low_stock_threshold")) product.setLowStockThreshold(((Number) req.get("low_stock_threshold")).intValue());
        if (req.containsKey("wholesale_enabled")) product.setWholesaleEnabled((boolean) req.get("wholesale_enabled"));
        if (req.containsKey("spec_enabled")) product.setSpecEnabled((boolean) req.get("spec_enabled"));
        if (req.containsKey("is_enabled")) product.setEnabled((boolean) req.get("is_enabled"));
        if (req.containsKey("initial_sales")) product.setInitialSales(((Number) req.get("initial_sales")).intValue());
        if (req.containsKey("sort_order")) product.setSortOrder(((Number) req.get("sort_order")).intValue());
        fulfillment.configure(product, req);
        productRepository.save(product);
        return toProductDetail(product);
    }

    @Override
    @Transactional
    public void updateProduct(UUID id, Map<String, Object> req) {
        Product product = productRepository.findById(id)
                .filter(p -> p.getIsDeleted() == 0)
                .orElseThrow(() -> new BusinessException(ErrorCode.PRODUCT_NOT_FOUND, "商品不存在"));
        if (req.containsKey("title")) product.setTitle((String) req.get("title"));
        if (req.containsKey("description")) product.setDescription((String) req.get("description"));
        if (req.containsKey("detail_md")) product.setDetailMd((String) req.get("detail_md"));
        if (req.containsKey("cover_url")) product.setCoverUrl((String) req.get("cover_url"));
        if (req.containsKey("base_price")) product.setBasePrice(new BigDecimal(req.get("base_price").toString()));
        if (req.containsKey("currency")) product.setCurrency((String) req.get("currency"));
        if (req.containsKey("delivery_type")) product.setDeliveryType((String) req.get("delivery_type"));
        if (req.containsKey("category_id")) product.setCategoryId(UUID.fromString((String) req.get("category_id")));
        if (req.containsKey("low_stock_threshold")) product.setLowStockThreshold(((Number) req.get("low_stock_threshold")).intValue());
        if (req.containsKey("wholesale_enabled")) product.setWholesaleEnabled((boolean) req.get("wholesale_enabled"));
        if (req.containsKey("spec_enabled")) product.setSpecEnabled((boolean) req.get("spec_enabled"));
        if (req.containsKey("is_enabled")) product.setEnabled((boolean) req.get("is_enabled"));
        if (req.containsKey("initial_sales")) product.setInitialSales(((Number) req.get("initial_sales")).intValue());
        if (req.containsKey("sort_order")) product.setSortOrder(((Number) req.get("sort_order")).intValue());
        fulfillment.configure(product, req);
        productRepository.save(product);
    }

    @Override
    @Transactional
    public void deleteProduct(UUID id) {
        Product product = productRepository.findById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.PRODUCT_NOT_FOUND, "商品不存在"));
        product.setIsDeleted(1);
        productRepository.save(product);
    }

    @Override
    public Object listSpecs(UUID productId) {
        return productSpecRepository.findByProductIdAndIsDeletedOrderBySortOrderAsc(productId, 0).stream()
                .map(this::toSpecMap).toList();
    }

    @Override
    @Transactional
    public void createSpec(UUID productId, Map<String, Object> req) {
        productRepository.findById(productId)
                .filter(p -> p.getIsDeleted() == 0)
                .orElseThrow(() -> new BusinessException(ErrorCode.PRODUCT_NOT_FOUND, "商品不存在"));

        String name = (String) req.get("name");
        if (productSpecRepository.existsByProductIdAndNameAndIsDeleted(productId, name, 0)) {
            throw new BusinessException(ErrorCode.SPEC_NAME_DUPLICATE, "同一商品下规格名称不能重复");
        }

        ProductSpec spec = new ProductSpec();
        spec.setProductId(productId);
        spec.setName(name);
        spec.setPrice(new BigDecimal(req.get("price").toString()));
        if (req.containsKey("is_visible")) spec.setVisible((boolean) req.get("is_visible"));
        if (req.containsKey("sort_order")) spec.setSortOrder(((Number) req.get("sort_order")).intValue());
        fulfillment.configure(spec,req);
        productSpecRepository.save(spec);
    }

    @Override
    @Transactional
    public void updateSpec(UUID productId, UUID specId, Map<String, Object> req) {
        ProductSpec spec = productSpecRepository.findById(specId)
                .filter(s -> s.getProductId().equals(productId) && s.getIsDeleted() == 0)
                .orElseThrow(() -> new BusinessException(ErrorCode.SPEC_NOT_FOUND, "规格不存在"));

        if (req.containsKey("name")) {
            String newName = (String) req.get("name");
            if (!newName.equals(spec.getName())
                    && productSpecRepository.existsByProductIdAndNameAndIsDeleted(productId, newName, 0)) {
                throw new BusinessException(ErrorCode.SPEC_NAME_DUPLICATE, "同一商品下规格名称不能重复");
            }
            spec.setName(newName);
        }
        if (req.containsKey("price")) spec.setPrice(new BigDecimal(req.get("price").toString()));
        if (req.containsKey("is_visible")) spec.setVisible((boolean) req.get("is_visible"));
        if (req.containsKey("sort_order")) spec.setSortOrder(((Number) req.get("sort_order")).intValue());
        fulfillment.configure(spec,req);
        productSpecRepository.save(spec);
    }

    @Override
    @Transactional
    public void deleteSpec(UUID productId, UUID specId) {
        ProductSpec spec = productSpecRepository.findById(specId)
                .filter(s -> s.getProductId().equals(productId))
                .orElseThrow(() -> new BusinessException(ErrorCode.SPEC_NOT_FOUND, "规格不存在"));

        // 自动作废该规格下的可用卡密（AVAILABLE → INVALID），避免留下永远无法售出的幽灵库存
        cardKeyRepository.updateStatusByProductIdAndSpecId(
                productId, specId, CardKeyStatus.AVAILABLE, CardKeyStatus.INVALID);

        spec.setIsDeleted(1);
        productSpecRepository.save(spec);
    }

    @Override
    public Object listWholesaleRules(UUID productId) {
        return wholesaleRuleRepository.findByProductIdOrderByMinQuantityAsc(productId).stream()
                .map(r -> {
                    Map<String, Object> m = new HashMap<>();
                    m.put("min_quantity", r.getMinQuantity());
                    m.put("unit_price", r.getUnitPrice());
                    return m;
                }).toList();
    }

    @Override
    @Transactional
    @SuppressWarnings("unchecked")
    public void setWholesaleRules(UUID productId, Map<String, Object> req) {
        UUID specId = req.containsKey("spec_id") && req.get("spec_id") != null
                ? UUID.fromString((String) req.get("spec_id")) : null;
        if (specId != null) {
            wholesaleRuleRepository.deleteByProductIdAndSpecId(productId, specId);
        } else {
            wholesaleRuleRepository.deleteByProductIdAndSpecIdIsNull(productId);
        }
        List<Map<String, Object>> rules = (List<Map<String, Object>>) req.get("rules");
        for (Map<String, Object> r : rules) {
            WholesaleRule rule = new WholesaleRule();
            rule.setProductId(productId);
            rule.setSpecId(specId);
            rule.setMinQuantity(((Number) r.get("min_quantity")).intValue());
            rule.setUnitPrice(new BigDecimal(r.get("unit_price").toString()));
            wholesaleRuleRepository.save(rule);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> personalized(Product product, Map<String, Object> map) {
        UUID userId = com.airecharge.context.RequestContext.getUserId();
        if (userId == null || companyPricingService.companyFor(userId) == null) return map;
        if (!product.isSpecEnabled()) {
            var quote = companyPricingService.resolve(userId, product, null, 1);
            map.put("base_price", quote.unitPrice()); map.put("price_source", quote.source()); map.put("quote_id", quote.quoteId()); map.put("company_name", quote.companyName());
            if ("COMPANY".equals(quote.source())) { map.put("wholesale_enabled", false); map.put("wholesale_rules", List.of()); }
        } else {
            var options = productSpecRepository.findByProductIdAndIsDeletedOrderBySortOrderAsc(product.getId(), 0);
            BigDecimal minimum = null;
            for (ProductSpec spec : options) {
                var quote = companyPricingService.resolve(userId, product, spec.getId(), 1);
                minimum = minimum == null ? quote.unitPrice() : minimum.min(quote.unitPrice());
                if (map.get("specs") instanceof List<?> entries) for (Object entry : entries) {
                    Map<String, Object> row = (Map<String, Object>) entry;
                    if (spec.getId().equals(row.get("id"))) { row.put("price", quote.unitPrice()); row.put("price_source", quote.source()); row.put("quote_id", quote.quoteId()); }
                }
            }
            if (minimum != null) map.put("base_price", minimum);
            map.put("company_name", companyPricingService.companyFor(userId).getName());
        }
        return map;
    }

    private Map<String, Object> toProductCard(Product p) {
        return toProductCard(p, false);
    }

    private Map<String, Object> toProductCard(Product p, boolean includeSpecs) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", p.getId());
        map.put("title", p.getTitle());
        map.put("description", p.getDescription());
        map.put("cover_url", p.getCoverUrl());
        map.put("base_price", p.getBasePrice());
        map.put("currency", p.getCurrency());
        map.put("category_id", p.getCategoryId());
        List<ProductSpec> specs = productSpecRepository.findByProductIdAndIsDeletedOrderBySortOrderAsc(p.getId(), 0);
        boolean hasSpecs = p.isSpecEnabled() && !specs.isEmpty();
        List<FulfillmentCatalog.PurchaseAvailability> choices = new ArrayList<>();
        List<Map<String, Object>> specDetails = new ArrayList<>();
        long stockAvailable = 0;
        boolean purchasable = false;
        for (ProductSpec spec : specs) {
            if (!hasSpecs && !includeSpecs) break;
            var cfg = FulfillmentCatalog.resolve(p, spec);
            var availability = fulfillment.purchaseAvailability(cfg);
            long stock = fulfillment.available(p, spec.getId(), cfg);
            if (hasSpecs) {
                choices.add(availability);
                stockAvailable += stock;
                purchasable |= stock > 0 && availability.available();
            }
            if (includeSpecs) specDetails.add(toSpecMap(spec, cfg, availability, stock));
        }
        var base = FulfillmentCatalog.resolve(p, (ProductSpec)null);
        if (!hasSpecs) stockAvailable = fulfillment.available(p, null, base);
        var availability = hasSpecs ? FulfillmentCatalog.combinedAvailability(choices) : fulfillment.purchaseAvailability(base);
        map.put("purchase_availability", availability);
        map.put("has_purchasable_option", hasSpecs ? purchasable : stockAvailable > 0 && availability.available());
        if (includeSpecs) map.put("specs", specDetails);
        map.put("stock_available", stockAvailable);
        map.put("has_specs", hasSpecs);
        map.put("delivery_type", p.getDeliveryType());
        putFulfillment(map, p);
        map.put("fulfillment_mode", base.mode());
        map.put("sales_count", orderItemRepository.sumQuantityByProductId(p.getId()));
        map.put("initial_sales", p.getInitialSales());
        map.put("created_at", p.getCreatedAt());
        return map;
    }

    private Map<String, Object> toProductDetail(Product p) {
        Map<String, Object> map = toProductCard(p, true);
        map.put("detail_md", p.getDetailMd());
        map.put("spec_enabled", p.isSpecEnabled());
        map.put("wholesale_enabled", p.isWholesaleEnabled());
        map.put("wholesale_rules", wholesaleRuleRepository.findByProductIdOrderByMinQuantityAsc(p.getId()).stream()
                .map(r -> {
                    Map<String, Object> m = new HashMap<>();
                    m.put("min_quantity", r.getMinQuantity());
                    m.put("unit_price", r.getUnitPrice());
                    m.put("spec_id", r.getSpecId());
                    return m;
                }).toList());
        return map;
    }

    private void putFulfillment(Map<String,Object> result, com.airecharge.recharge.FulfillmentFields item) {
        result.put("fulfillment_mode",item.getFulfillmentMode());
        result.put("provider_code",item.getProviderCode());
        result.put("upstream_product",item.getUpstreamProduct());
        result.put("upstream_plan",item.getUpstreamPlan());
    }

    private Map<String, Object> toSpecMap(ProductSpec s) {
        var product = productRepository.findById(s.getProductId()).orElseThrow();
        var cfg = FulfillmentCatalog.resolve(product, s);
        return toSpecMap(s, cfg, fulfillment.purchaseAvailability(cfg), fulfillment.available(product, s.getId(), cfg));
    }

    private Map<String, Object> toSpecMap(ProductSpec s, FulfillmentCatalog.Config config,
            FulfillmentCatalog.PurchaseAvailability availability, long stock) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", s.getId());
        map.put("name", s.getName());
        map.put("price", s.getPrice());
        putFulfillment(map, s);
        map.put("effective_fulfillment_mode", config.mode());
        map.put("purchase_availability", availability);
        map.put("stock_available", stock);
        // 有效卡密数量（AVAILABLE/SOLD/LOCKED），用于前端判断删除规格时是否需要确认
        map.put("card_key_count", cardKeyRepository.countByProductIdAndSpecIdExcludingStatus(
                s.getProductId(), s.getId(), CardKeyStatus.INVALID));
        return map;
    }
}
