package com.airecharge.service.impl;

import com.airecharge.constant.ErrorCode;
import com.airecharge.constant.OrderStatus;
import com.airecharge.constant.OrderType;
import com.airecharge.entity.*;
import com.airecharge.exception.BusinessException;
import com.airecharge.repository.*;
import com.airecharge.service.MockPaymentService;
import com.airecharge.service.OrderService;
import com.airecharge.service.PaymentService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;

@Slf4j
@Service
@RequiredArgsConstructor
public class OrderServiceImpl implements OrderService {

    private final OrderRepository orderRepository;
    private final OrderItemRepository orderItemRepository;
    private final ProductRepository productRepository;
    private final ProductSpecRepository productSpecRepository;
    private final com.airecharge.finance.CompanyPricingService companyPricingService;
    private final CartItemRepository cartItemRepository;
    private final com.airecharge.wallet.WalletService wallets;
    private final com.airecharge.wallet.PaidOrderService paidOrders;
    private final com.airecharge.recharge.FulfillmentCatalog fulfillment;
    private final SiteConfigRepository siteConfigRepository;
    private final PaymentService paymentService;
    private final MockPaymentService mockPayments;
    private final org.springframework.transaction.support.TransactionTemplate transactions;
    private final WebhookServiceImpl confirmations;

    @Override
    public Map<String, Object> createDirectOrder(
            Map<String, Object> req, UUID userId, String clientIp, String sessionToken) {
        return checkout(OrderType.DIRECT, req, userId, clientIp, sessionToken);
    }

    @Override
    public Map<String, Object> createCartOrder(
            Map<String, Object> req, UUID userId, String clientIp, String sessionToken) {
        return checkout(OrderType.CART, req, userId, clientIp, sessionToken);
    }

    private record Prepared(Order order, boolean replay) {}

    private Map<String, Object> checkout(
            OrderType type, Map<String, Object> req, UUID owner, String ip, String session) {
        String method = (String) req.get("payment_method");
        String device = (String) req.get("device");
        if (MockPaymentService.CHANNEL_CODE.equals(method)) mockPayments.requireEnabled();
        String key = checkoutKey(req, owner, type);
        if ("wallet".equals(method) || MockPaymentService.CHANNEL_CODE.equals(method)) {
            return transactions.execute(
                    tx -> {
                        var result = prepare(type, req, owner, ip, session, key);
                        return buildOrderResult(result.order(), device);
                    });
        }
        // A gateway can accept out_trade_no even if the response is lost. Commit that number first.
        var independent =
                new org.springframework.transaction.support.TransactionTemplate(
                        transactions.getTransactionManager());
        independent.setPropagationBehavior(
                org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        Prepared result;
        try {
            result = independent.execute(tx -> prepare(type, req, owner, ip, session, key));
        } catch (org.springframework.dao.DataIntegrityViolationException concurrent) {
            // Unique index arbitration for simultaneous guest requests carrying the same key.
            result =
                    independent.execute(
                            tx ->
                                    replay(type, req, owner, session, key)
                                            .orElseThrow(() -> concurrent));
        }
        UUID orderId = result.order().getId();
        boolean replay = result.replay();
        return independent.execute(
                tx -> {
                    Order order = orderRepository.findByIdForUpdate(orderId).orElseThrow();
                    if (replay
                            && order.getStatus() == OrderStatus.PENDING
                            && order.getExpiresAt().isAfter(LocalDateTime.now())
                            && order.getPaymentUrl() == null
                            && order.getQrcodeUrl() == null) {
                        confirmations.refresh(orderId);
                    }
                    return buildOrderResult(order, device);
                });
    }

    private Prepared prepare(
            OrderType type,
            Map<String, Object> req,
            UUID owner,
            String ip,
            String session,
            String key) {
        // The owner's row serializes independent carts and recurring direct checkout requests for
        // registered users.
        if (owner != null) wallets.lockActiveUser(owner);
        var existing = replay(type, req, owner, session, key);
        if (existing.isPresent()) return existing.get();
        Order order;
        if (type == OrderType.DIRECT) order = createDirect(req, owner, ip, session, key);
        else {
            var cart =
                    owner != null
                            ? cartItemRepository.lockUserCart(owner)
                            : session == null || session.isBlank()
                                    ? List.<CartItem>of()
                                    : cartItemRepository.lockGuestCart(session);
            // A simultaneous checkout may have consumed the cart and committed its merchant order.
            if (cart.isEmpty())
                return replay(type, req, owner, session, key)
                        .orElseThrow(() -> new BusinessException(ErrorCode.CART_EMPTY, "购物车为空"));
            order = createCart(req, owner, ip, session, key, cart);
        }
        paymentService.captureChannel(order);
        return new Prepared(order, false);
    }

    private Optional<Prepared> replay(
            OrderType type, Map<String, Object> req, UUID owner, String session, String key) {
        return orderRepository
                .findByIdempotencyKey(key)
                .map(
                        order -> {
                            if (!ownsCheckout(order,owner,session) || type != order.getOrderType())
                                throw new BusinessException(ErrorCode.BAD_REQUEST, "请求编号已被使用");
                            verifyReplay(order, req);
                            return new Prepared(order, true);
                        });
    }

    private Order createDirect(
            Map<String, Object> req,
            UUID userId,
            String clientIp,
            String sessionToken,
            String idempotencyKey) {
        UUID productId = UUID.fromString((String) req.get("product_id"));
        UUID specId =
                req.get("spec_id") != null ? UUID.fromString((String) req.get("spec_id")) : null;
        int quantity = ((Number) req.get("quantity")).intValue();
        String email = (String) req.get("email");

        // F4: 购买数量校验（读取后台配置，兜底 999）
        int maxQuantity = getMaxPurchasePerUser();
        if (quantity < 1 || quantity > maxQuantity) {
            throw new BusinessException(
                    ErrorCode.PURCHASE_LIMIT_EXCEEDED,
                    "购买数量无效，允许范围 1~" + maxQuantity,
                    Map.of("max", maxQuantity));
        }

        // F14: 提前提取 email，用于 pending 订单限制（email + IP 双维度防刷）
        checkPendingOrderLimits(userId, clientIp, email);
        String paymentMethod = (String) req.get("payment_method");

        Product product = productRepository.findById(productId)
                .filter(p -> p.getIsDeleted() == 0 && p.isEnabled())
                .orElseThrow(() -> new BusinessException(ErrorCode.PRODUCT_NOT_FOUND, "商品不存在或已下架"));

        // F18: 规格模式安全校验 — 防止通过伪造 spec_id 访问非当前模式的库存池或获取不同价格
        validateSpecConsistency(product, specId);

        // Stock check (advisory)
        long available = fulfillment.available(product, specId);
        if (available < quantity) {
            throw new BusinessException(ErrorCode.INSUFFICIENT_STOCK, "库存不足",
                    Map.of("available", available));
        }

        var priceQuote = companyPricingService.resolve(userId, product, specId, quantity);
        BigDecimal unitPrice = priceQuote.unitPrice();
        BigDecimal totalAmount = unitPrice.multiply(BigDecimal.valueOf(quantity));
        companyPricingService.assertExpectedTotal(req.get("expected_total"), totalAmount);
        if (totalAmount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "订单金额异常，请联系客服");
        }
        int expireMinutes = getConfigInt("order_expire_minutes", 15);

        Order order = new Order();
        order.setUserId(userId);
        order.setCompanyId(priceQuote.companyId());
        order.setCompanyName(priceQuote.companyName());
        order.setEmail(email);
        order.setTotalAmount(totalAmount);
        order.setActualAmount(totalAmount);
        order.setStatus(OrderStatus.PENDING);
        order.setOrderType(OrderType.DIRECT);
        order.setPaymentMethod(paymentMethod);
        if (Boolean.TRUE.equals(req.get("invoice_requested"))) {
            if (userId == null || "wallet".equals(paymentMethod))
                throw new BusinessException(ErrorCode.BAD_REQUEST, "商品开票需要登录并使用外部支付渠道");
            order.setInvoiceRequested(true);
        }
        order.setExpiresAt(LocalDateTime.now().plusMinutes(expireMinutes));
        order.setIdempotencyKey(idempotencyKey);
        order.setClientIp(clientIp);
        order.setSessionToken(sessionToken);
        orderRepository.save(order);

        String specName = null;
        if (specId != null) {
            ProductSpec spec = productSpecRepository.findById(specId).orElse(null);
            specName = spec != null ? spec.getName() : null;
        }

        OrderItem item = new OrderItem();
        item.setOrderId(order.getId());
        item.setProductId(productId);
        item.setSpecId(specId);
        item.setProductTitle(product.getTitle());
        item.setSpecName(specName);
        item.setQuantity(quantity);
        item.setUnitPrice(unitPrice);
        item.setCompanyQuoteId(priceQuote.quoteId());
        item.setPriceSource(priceQuote.source());
        item.setSubtotal(totalAmount);
        fulfillment.snapshot(item, product, userId, paymentMethod);
        orderItemRepository.save(item);

        return order;
    }

    private Order createCart(
            Map<String, Object> req,
            UUID userId,
            String clientIp,
            String sessionToken,
            String idempotencyKey,
            List<CartItem> cartItems) {
        String email = (String) req.get("email");
        checkPendingOrderLimits(userId, clientIp, email);
        String paymentMethod = (String) req.get("payment_method");

        // 购物车每项数量校验（与直接下单统一上限）
        int maxQuantity = getMaxPurchasePerUser();
        for (CartItem ci : cartItems) {
            if (ci.getQuantity() < 1 || ci.getQuantity() > maxQuantity) {
                throw new BusinessException(ErrorCode.PURCHASE_LIMIT_EXCEEDED,
                        "购买数量无效，允许范围 1~" + maxQuantity,
                        Map.of("max", maxQuantity));
            }
        }

        int expireMinutes = getConfigInt("order_expire_minutes", 15);
        BigDecimal totalAmount = BigDecimal.ZERO;

        Order order = new Order();
        order.setUserId(userId);
        order.setEmail(email);
        order.setStatus(OrderStatus.PENDING);
        order.setOrderType(OrderType.CART);
        order.setPaymentMethod(paymentMethod);
        if (Boolean.TRUE.equals(req.get("invoice_requested"))) {
            if (userId == null || "wallet".equals(paymentMethod))
                throw new BusinessException(ErrorCode.BAD_REQUEST, "商品开票需要登录并使用外部支付渠道");
            order.setInvoiceRequested(true);
        }
        order.setExpiresAt(LocalDateTime.now().plusMinutes(expireMinutes));
        order.setIdempotencyKey(idempotencyKey);
        order.setClientIp(clientIp);
        order.setSessionToken(sessionToken);
        orderRepository.save(order);

        for (CartItem ci : cartItems) {
            // F15: 防御性数量校验 — 购物车项数量必须为正整数，防止负数数量绕过价格计算
            if (ci.getQuantity() < 1) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "购物车包含无效数量，请刷新购物车后重试");
            }

            Product product =
                    productRepository
                            .findById(ci.getProductId())
                            .filter(p -> p.getIsDeleted() == 0 && p.isEnabled())
                            .orElseThrow(
                                    () ->
                                            new BusinessException(
                                                    ErrorCode.PRODUCT_NOT_FOUND, "商品不存在或已下架"));

            // F18: 规格模式安全校验
            validateSpecConsistency(product, ci.getSpecId());

            // Advisory stock check (same pattern as createDirectOrder)
            long available = fulfillment.available(product, ci.getSpecId());
            if (available < ci.getQuantity()) {
                throw new BusinessException(ErrorCode.INSUFFICIENT_STOCK,
                        "商品「" + product.getTitle() + "」库存不足",
                        Map.of("available", available, "title", product.getTitle()));
            }

            var priceQuote = companyPricingService.resolve(userId, product, ci.getSpecId(), ci.getQuantity());
            BigDecimal unitPrice = priceQuote.unitPrice();
            order.setCompanyId(priceQuote.companyId());
            order.setCompanyName(priceQuote.companyName());
            BigDecimal subtotal = unitPrice.multiply(BigDecimal.valueOf(ci.getQuantity()));
            totalAmount = totalAmount.add(subtotal);

            String specName = null;
            if (ci.getSpecId() != null) {
                ProductSpec spec = productSpecRepository.findById(ci.getSpecId()).orElse(null);
                specName = spec != null ? spec.getName() : null;
            }

            OrderItem item = new OrderItem();
            item.setOrderId(order.getId());
            item.setProductId(ci.getProductId());
            item.setSpecId(ci.getSpecId());
            item.setProductTitle(product.getTitle());
            item.setSpecName(specName);
            item.setQuantity(ci.getQuantity());
            item.setUnitPrice(unitPrice);
            item.setCompanyQuoteId(priceQuote.quoteId());
            item.setPriceSource(priceQuote.source());
            item.setSubtotal(subtotal);
            fulfillment.snapshot(item, product, userId, paymentMethod);
            orderItemRepository.save(item);
        }

        // F16: 订单金额必须为正数 — 防止负数商品价格叠加导致极低金额下单
        if (totalAmount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "订单金额异常，请联系客服");
        }

        order.setTotalAmount(totalAmount);
        companyPricingService.assertExpectedTotal(req.get("expected_total"), totalAmount);
        order.setActualAmount(totalAmount);
        orderRepository.save(order);

        // Clear cart after order creation to prevent duplicate orders from same cart items
        for (CartItem ci : cartItems) {
            cartItemRepository.delete(ci);
        }

        return order;
    }

    @Override
    @Transactional(readOnly=true)
    public UUID findCheckoutReceipt(String key,String type,String method,UUID userId,String sessionToken) {
        if(key==null || key.isBlank() || key.length()>255 || !("DIRECT".equals(type) || "CART".equals(type))
                || (userId==null && (sessionToken==null || sessionToken.isBlank()))) throw receiptNotFound();
        String databaseKey="wallet".equals(method) ? "wallet/"+type+"/"+userId+"/"+key.trim() : key.trim();
        return orderRepository.findByIdempotencyKey(databaseKey)
                .filter(order -> order.getOrderType().name().equals(type) && Objects.equals(method,order.getPaymentMethod()))
                .filter(order -> ownsCheckout(order,userId,sessionToken))
                .map(Order::getId).orElseThrow(this::receiptNotFound);
    }

    private BusinessException receiptNotFound() {
        return new BusinessException(ErrorCode.ORDER_NOT_FOUND,"未找到当前账户或会话的结账记录",org.springframework.http.HttpStatus.NOT_FOUND);
    }

    private boolean ownsCheckout(Order order,UUID userId,String sessionToken) {
        return userId!=null ? userId.equals(order.getUserId()) :
                order.getUserId()==null && sessionToken!=null && !sessionToken.isBlank() && sessionToken.equals(order.getSessionToken());
    }

    @Override
    @Transactional
    public Map<String, Object> getOrderStatus(UUID orderId) {
        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new BusinessException(ErrorCode.ORDER_NOT_FOUND, "订单不存在"));
        // Auto expire check
        if (order.getStatus() == OrderStatus.PENDING && order.getExpiresAt().isBefore(LocalDateTime.now())) {
            order.setStatus(OrderStatus.EXPIRED);
            orderRepository.save(order);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("order_id", order.getId());
        result.put("status", order.getStatus().name());
        result.put("payment_state", order.paymentState());
        result.put("payment_method", order.getPaymentMethod());
        result.put("invoice_requested", order.isInvoiceRequested());
        result.put("order_type", order.getOrderType());
        if (order.getStatus() == OrderStatus.PENDING) {
            result.put("pay_url", com.airecharge.utils.PaymentLinks.safe(order.getPaymentUrl()));
            result.put("qrcode_url", com.airecharge.utils.PaymentLinks.safe(order.getQrcodeUrl()));
        }
        result.put("mock_payment", mockPayments.isEnabled()
                && MockPaymentService.CHANNEL_CODE.equals(order.getPaymentMethod()));
        result.put("expires_at", order.getExpiresAt());
        // 返回服务端计算的剩余秒数，前端倒计时以此为准，不受客户端时钟影响
        if (order.getStatus() == OrderStatus.PENDING) {
            long remainingSeconds = Duration.between(LocalDateTime.now(), order.getExpiresAt()).getSeconds();
            result.put("remaining_seconds", Math.max(0, remainingSeconds));
        } else {
            result.put("remaining_seconds", 0);
        }
        if (order.getStatus() == OrderStatus.PENDING) {
            // 优先返回二维码 URL（PC），其次 H5 跳转链接（移动端）
            Object effectiveUrl =
                    result.get("qrcode_url") != null
                            ? result.get("qrcode_url")
                            : result.get("pay_url");
            if (effectiveUrl != null) {
                result.put("payment_url", effectiveUrl);
            }
        }
        return result;
    }

    @Override
    @Transactional
    public Map<String, Object> refreshOrderStatus(UUID orderId) {
        // In a real implementation, this would query the payment provider
        return getOrderStatus(orderId);
    }

    @Override
    @Scheduled(fixedRate = 60000)
    @Transactional
    public void expireOrders() {
        orderRepository.expirePending(LocalDateTime.now());
    }

    private void checkPendingOrderLimits(UUID userId, String clientIp, String email) {
        // 邮箱和 IP 共用同一配置值（面板"最大待支付订单数"）
        int maxPending = getConfigInt("max_pending_orders_per_user", 5);

        if (userId != null) {
            long pending = orderRepository.countByUserIdAndStatus(userId, OrderStatus.PENDING);
            if (pending >= maxPending) {
                throw new BusinessException(ErrorCode.UNPAID_ORDER_EXISTS, "您有未支付的订单，请先完成支付或等待过期");
            }
        }
        if (clientIp != null) {
            long pending = orderRepository.countByClientIpAndStatus(clientIp, OrderStatus.PENDING);
            if (pending >= maxPending) {
                throw new BusinessException(ErrorCode.UNPAID_ORDER_EXISTS, "您有未支付的订单，请先完成支付或等待过期");
            }
        }
        // F14: 邮箱维度 pending 订单限制 — 防止通过 IP 轮换绕过限制
        if (email != null && !email.isBlank()) {
            long pending = orderRepository.countByEmailAndStatus(email, OrderStatus.PENDING);
            if (pending >= maxPending) {
                throw new BusinessException(
                        ErrorCode.UNPAID_ORDER_EXISTS, "该邮箱有未支付的订单，请先完成支付或等待过期");
            }
        }
    }

    private Map<String, Object> buildOrderResult(Order order, String device) {
        List<OrderItem> items = orderItemRepository.findByOrderId(order.getId());
        Map<String, Object> payment;
        if (order.getStatus() == OrderStatus.PENDING
                && !order.getExpiresAt().isAfter(LocalDateTime.now())) {
            order.setStatus(OrderStatus.EXPIRED);
        }
        if (order.getStatus() != OrderStatus.PENDING) {
            payment = Map.of("order_id", order.getId(), "status", order.getStatus());
        } else if ("wallet".equals(order.getPaymentMethod())) {
            paidOrders.payFromWallet(order.getId(), order.getUserId());
            payment = Map.of("order_id", order.getId(), "status", order.getStatus());
        } else {
            payment =
                    paymentService.createPayment(
                            order.getId(),
                            order.getPaymentMethod(),
                            order.getActualAmount(),
                            device);
        }
        Map<String, Object> orderDetail = toOrderDetail(order, items);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("order", orderDetail);
        result.put("payment", payment);
        return result;
    }

    private Map<String, Object> toOrderDetail(Order o, List<OrderItem> items) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", o.getId());
        map.put("total_amount", o.getTotalAmount());
        map.put("actual_amount", o.getActualAmount());
        map.put("company_id", o.getCompanyId());
        map.put("company_name", o.getCompanyName());
        map.put("status", o.getStatus().name());
        map.put("payment_state",o.paymentState());
        map.put("order_type", o.getOrderType().name());
        map.put("payment_method", o.getPaymentMethod());
        map.put("created_at", o.getCreatedAt());
        map.put("email", o.getEmail());
        map.put("expires_at", o.getExpiresAt());
        map.put("paid_at", o.getPaidAt());
        map.put("delivered_at", o.getDeliveredAt());
        map.put("items", items.stream().map(i -> {
            Map<String, Object> im = new LinkedHashMap<>();
            im.put("id", i.getId());
            im.put("product_id", i.getProductId());
            im.put("product_title", i.getProductTitle());
            im.put("spec_name", i.getSpecName());
            im.put("quantity", i.getQuantity());
            im.put("unit_price", i.getUnitPrice());
            im.put("price_source", i.getPriceSource());
            im.put("subtotal", i.getSubtotal());
            return im;
        }).toList());
        return map;
    }

    /**
     * F18: 规格模式安全校验
     * - specEnabled=true 且有规格时，必须提供 spec_id（防止跨池分配卡密）
     * - specEnabled=false 时，不允许传 spec_id（防止绕过模式获取规格价格）
     */
    private void validateSpecConsistency(Product product, UUID specId) {
        if (product.isSpecEnabled()) {
            List<ProductSpec> activeSpecs = productSpecRepository
                    .findByProductIdAndIsDeletedOrderBySortOrderAsc(product.getId(), 0);
            if (!activeSpecs.isEmpty() && specId == null) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "该商品需要选择规格");
            }
        } else {
            if (specId != null) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "该商品不支持规格选择");
            }
        }
    }

    /** 每用户单次最大购买数量，后台可配，兜底 999（配置异常或 ≤ 0 时回退） */
    private int getMaxPurchasePerUser() {
        int val = getConfigInt("max_purchase_per_user", 999);
        return (val > 0 && val <= 999) ? val : 999;
    }

    private void verifyReplay(Order order, Map<String, Object> req) {
        boolean matches =
                Objects.equals(order.getEmail(), req.get("email"))
                        && Objects.equals(order.getPaymentMethod(), req.get("payment_method"))
                        && order.isInvoiceRequested()
                                == Boolean.TRUE.equals(req.get("invoice_requested"));
        if (order.getOrderType() == OrderType.DIRECT) {
            List<OrderItem> lines = orderItemRepository.findByOrderId(order.getId());
            matches =
                    matches
                            && lines.size() == 1
                            && lines.getFirst()
                                    .getProductId()
                                    .toString()
                                    .equals(req.get("product_id"))
                            && Objects.equals(
                                    Objects.toString(lines.getFirst().getSpecId(), null),
                                    req.get("spec_id"))
                            && req.get("quantity") instanceof Number quantity
                            && quantity.intValue() == lines.getFirst().getQuantity();
        }
        if (!matches) throw new BusinessException(ErrorCode.BAD_REQUEST, "请求编号已用于不同商品订单");
        companyPricingService.assertExpectedTotal(
                req.get("expected_total"), order.getActualAmount());
    }

    private String checkoutKey(Map<String, Object> req, UUID owner, OrderType type) {
        String key = (String) req.get("idempotency_key");
        if (!"wallet".equals(req.get("payment_method"))) {
            if (key == null && MockPaymentService.CHANNEL_CODE.equals(req.get("payment_method")))
                return UUID.randomUUID().toString();
            key = com.airecharge.finance.FinanceSupport.text(key, 200, "支付请求编号");
            if (key.startsWith("wallet/") || key.startsWith("recharge/"))
                throw new BusinessException(ErrorCode.BAD_REQUEST, "无效请求编号");
            return key;
        }
        if (owner == null) throw new BusinessException(ErrorCode.BAD_REQUEST, "请登录后使用余额");
        return "wallet/"
                + type
                + "/"
                + owner
                + "/"
                + com.airecharge.finance.FinanceSupport.text(key, 100, "余额支付请求编号");
    }

    private int getConfigInt(String key, int defaultValue) {
        return siteConfigRepository.findByConfigKey(key)
                .map(c -> {
                    try { return Integer.parseInt(c.getConfigValue()); }
                    catch (Exception e) { return defaultValue; }
                }).orElse(defaultValue);
    }
}
