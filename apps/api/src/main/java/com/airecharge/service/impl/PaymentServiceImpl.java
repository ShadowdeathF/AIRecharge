package com.airecharge.service.impl;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.airecharge.constant.ErrorCode;
import com.airecharge.entity.Order;
import com.airecharge.entity.OrderItem;
import com.airecharge.entity.PaymentChannel;
import com.airecharge.entity.EpayChannelRevision;
import com.airecharge.repository.EpayChannelRevisionRepository;
import com.airecharge.utils.PaymentLinks;
import org.springframework.transaction.annotation.Transactional;
import com.airecharge.exception.BusinessException;
import com.airecharge.repository.OrderItemRepository;
import com.airecharge.repository.OrderRepository;
import com.airecharge.repository.PaymentChannelRepository;
import com.airecharge.service.EpayService;
import com.airecharge.service.AlipayGateway;
import com.airecharge.service.EpayService.ChannelConfig;
import com.airecharge.service.EpayService.EpayResult;
import com.airecharge.service.PaymentService;
import com.airecharge.service.MockPaymentService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentServiceImpl implements PaymentService {

    /** channel_code → 易支付 type 映射（仅 provider_type=epay 时使用） */
    private static final Map<String, String> EPAY_TYPE_MAP = Map.of(
            "alipay", "alipay",
            "wechat", "wxpay"
    );

    private final PaymentChannelRepository paymentChannelRepository;
    private final OrderRepository orderRepository;
    private final OrderItemRepository orderItemRepository;
    private final EpayService epayService;
    private final ObjectMapper objectMapper;
    private final MockPaymentService mockPayments;
    private final EpayChannelRevisionRepository revisions;
    private final AlipayGateway alipay;

    @Override
    @Transactional
    public void captureChannel(Order order) {
        String method = order.getPaymentMethod();
        if ("wallet".equals(method) || MockPaymentService.CHANNEL_CODE.equals(method)) {
            if (MockPaymentService.CHANNEL_CODE.equals(method)) mockPayments.requireEnabled();
            order.setPaymentFeeRate(BigDecimal.ZERO);
            order.setPaymentFeeAmount(BigDecimal.ZERO);
            return;
        }
        if (order.getEpayRevisionId() != null) return;
        if (method == null || !EPAY_TYPE_MAP.containsKey(method)) throw channelUnavailable();
        PaymentChannel channel = paymentChannelRepository.lockForCheckout(method)
                .filter(PaymentChannel::isEnabled)
                .filter(c -> "epay".equals(c.getProviderType())
                        || ("alipay".equals(method) && AlipayGateway.PROVIDER.equals(c.getProviderType())))
                .orElseThrow(PaymentServiceImpl::channelUnavailable);
        BigDecimal rate = channel.getFeeRate();
        if (rate == null || rate.signum() < 0 || rate.compareTo(BigDecimal.ONE) > 0)
            throw new BusinessException(ErrorCode.CHANNEL_UNAVAILABLE, "支付渠道费率无效");
        if (AlipayGateway.PROVIDER.equals(channel.getProviderType())) {
            alipay.profile(parseConfigData(channel.getConfigData()).get("profile"));
        } else {
            parseChannelConfig(channel.getConfigData(), method);
        }
        if (channel.getEpayRevisionId() == null) {
            var revision = revisions.saveAndFlush(new EpayChannelRevision(channel));
            channel.setEpayRevisionId(revision.getId());
        }
        order.setEpayRevisionId(channel.getEpayRevisionId());
        order.setPaymentFeeRate(rate);
        order.setPaymentFeeAmount(order.getActualAmount().multiply(rate).setScale(2, java.math.RoundingMode.HALF_UP));
    }

    private static BusinessException channelUnavailable() {
        return new BusinessException(ErrorCode.CHANNEL_UNAVAILABLE, "支付渠道不可用");
    }

    public ChannelConfig confirmationConfig(Order order) {
        return revision(order).filter(r -> "epay".equals(r.getProviderType()))
                .map(revision -> parseChannelConfig(revision.getConfigData(), revision.getChannelCode()))
                .orElse(null);
    }

    public AlipayGateway.Profile alipayConfirmationConfig(Order order) {
        return revision(order).filter(r -> AlipayGateway.PROVIDER.equals(r.getProviderType()))
                .map(r -> alipay.profile(parseConfigData(r.getConfigData()).get("profile")))
                .orElse(null);
    }

    private java.util.Optional<EpayChannelRevision> revision(Order order) {
        if (order.getEpayRevisionId() == null) return java.util.Optional.empty();
        return revisions.findById(order.getEpayRevisionId())
                .filter(r -> r.getChannelCode().equals(order.getPaymentMethod()));
    }

    @Override
    public Map<String, Object> createPayment(UUID orderId, String paymentMethod, BigDecimal amount) {
        return createPayment(orderId, paymentMethod, amount, null);
    }

    @Override
    public Map<String, Object> createPayment(UUID orderId, String paymentMethod, BigDecimal amount, String device) {
        if (MockPaymentService.CHANNEL_CODE.equals(paymentMethod)) {
            mockPayments.requireEnabled();
            Order order = orderRepository.findById(orderId)
                    .orElseThrow(() -> new BusinessException(ErrorCode.ORDER_NOT_FOUND, "订单不存在"));
            if(order.getPaymentFeeRate()==null) {
                order.setPaymentFeeRate(BigDecimal.ZERO);
                order.setPaymentFeeAmount(BigDecimal.ZERO);
                orderRepository.save(order);
            }
            return buildResult(order);
        }
        if (paymentMethod == null || !EPAY_TYPE_MAP.containsKey(paymentMethod)) throw channelUnavailable();
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new BusinessException(ErrorCode.ORDER_NOT_FOUND, "订单不存在"));

        if(!paymentMethod.equals(order.getPaymentMethod()) || order.getActualAmount()==null || order.getActualAmount().compareTo(amount)!=0)
            throw new BusinessException(ErrorCode.BAD_REQUEST, "支付参数与订单快照不一致");
        if (order.getStatus()!=com.airecharge.constant.OrderStatus.PENDING) return buildResult(order);
        if (PaymentLinks.safe(order.getPaymentUrl()) != null || PaymentLinks.safe(order.getQrcodeUrl()) != null) {
            log.info("Returning cached payment URL for order: {}", orderId);
            return buildResult(order);
        }

        var direct = alipayConfirmationConfig(order);
        if (direct != null) {
            order.setPaymentUrl(alipay.checkout(direct, orderId, amount, order.getExpiresAt(), device));
            orderRepository.save(order);
        } else {
            ChannelConfig config = confirmationConfig(order);
            if (config == null) throw new BusinessException(ErrorCode.CHANNEL_UNAVAILABLE, "订单缺少原商户配置，请联系管理员核实");
            createEpayPayment(config, order, paymentMethod, amount, device);
        }
        return buildResult(order);
    }

    /**
     * 易支付下单流程
     */
    private void createEpayPayment(ChannelConfig config, Order order, String paymentMethod, BigDecimal amount, String device) {
        String epayType = EPAY_TYPE_MAP.get(paymentMethod.toLowerCase());
        if (epayType == null) {
            throw new BusinessException(ErrorCode.CHANNEL_UNAVAILABLE, "该渠道不支持易支付");
        }

        String productName = order.getOrderType()==com.airecharge.constant.OrderType.WALLET_RECHARGE ? "账户充值" : buildProductName(order.getId());

        EpayResult epayResult = epayService.createPayment(
                config,
                order.getId().toString(),
                epayType,
                productName,
                amount,
                order.getClientIp(),
                device
        );

        // 分别存储：payUrl 是 H5 跳转链接，qrcodeUrl 是二维码 URL
        order.setPaymentUrl(epayResult.payUrl());
        order.setQrcodeUrl(epayResult.qrcodeUrl());
        order.setEpayTradeNo(epayResult.tradeNo());
        orderRepository.save(order);
    }

    /**
     * 从渠道的 config_data JSON 构建 EpayService.ChannelConfig。
     * 所有必填字段均从数据库渠道配置读取，缺失则抛出异常。
     */
    private ChannelConfig parseChannelConfig(String configData, String channelCode) {
        Map<String, String> cfg = parseConfigData(configData);

        String pid = requireConfig(cfg, "pid", channelCode);
        String key = requireConfig(cfg, "key", channelCode);
        String apiUrl = requireConfig(cfg, "api_url", channelCode);
        String notifyUrl = requireConfig(cfg, "notify_url", channelCode);
        String returnUrl = requireConfig(cfg, "return_url", channelCode);

        return new ChannelConfig(pid, key, apiUrl, notifyUrl, returnUrl);
    }

    private Map<String, Object> buildResult(Order order) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("order_id", order.getId());
        result.put("mock_payment", MockPaymentService.CHANNEL_CODE.equals(order.getPaymentMethod()) && mockPayments.isEnabled());
        // payment_url: 兼容旧逻辑，优先返回 qrcodeUrl（PC 二维码），fallback 到 paymentUrl（H5 跳转）
        String qrcode = PaymentLinks.safe(order.getQrcodeUrl());
        String payUrl = PaymentLinks.safe(order.getPaymentUrl());
        result.put("payment_url", qrcode != null ? qrcode : payUrl);
        result.put("qrcode_url", qrcode);
        result.put("pay_url", payUrl);
        result.put("expires_at", order.getExpiresAt());

        return result;
    }

    private String buildProductName(UUID orderId) {
        List<OrderItem> items = orderItemRepository.findByOrderId(orderId);
        if (items.isEmpty()) return "AI Recharge 订单";
        String firstName = items.getFirst().getProductTitle();
        if (items.size() == 1) return firstName;
        return firstName + " 等" + items.size() + "件商品";
    }

    private Map<String, String> parseConfigData(String configData) {
        if (configData == null || configData.isBlank()) return Map.of();
        try {
            Map<String, Object> raw = objectMapper.readValue(configData, new TypeReference<>() {});
            Map<String, String> result = new LinkedHashMap<>();
            for (var entry : raw.entrySet()) {
                if (entry.getValue() != null) {
                    result.put(entry.getKey(), entry.getValue().toString());
                }
            }
            return result;
        } catch (Exception e) {
            log.warn("Failed to parse payment channel configuration");
            return Map.of();
        }
    }

    /** repay 最小间隔（秒），防止频繁调用冲击支付网关 */
    private static final int REPAY_COOLDOWN_SECONDS = 10;

    @Override
    @org.springframework.transaction.annotation.Transactional
    public Map<String, Object> repay(UUID orderId, String device, UUID requestUserId) {
        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new BusinessException(ErrorCode.ORDER_NOT_FOUND, "订单不存在"));

        // F9: 归属校验 — 已登录用户只能 repay 自己的订单
        if (order.getUserId() != null
                && !order.getUserId().equals(requestUserId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "无权操作此订单");
        }

        if (order.getStatus() != com.airecharge.constant.OrderStatus.PENDING) {
            throw new BusinessException(ErrorCode.ORDER_EXPIRED, "订单状态不允许重新支付");
        }

        if (order.getExpiresAt().isBefore(java.time.LocalDateTime.now())) {
            order.setStatus(com.airecharge.constant.OrderStatus.EXPIRED);
            orderRepository.save(order);
            throw new BusinessException(ErrorCode.ORDER_EXPIRED, "订单已过期");
        }

        // 频率限制：距上次更新不足 REPAY_COOLDOWN_SECONDS 秒则拒绝
        if (order.getUpdatedAt() != null
                && order.getUpdatedAt().plusSeconds(REPAY_COOLDOWN_SECONDS).isAfter(java.time.LocalDateTime.now())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "操作过于频繁，请稍后再试");
        }

        // Preserve the original gateway trade and reuse its existing checkout link.
        if (PaymentLinks.safe(order.getPaymentUrl()) != null || PaymentLinks.safe(order.getQrcodeUrl()) != null) {
            return buildResult(order);
        }
        if (order.getEpayTradeNo() != null && !order.getEpayTradeNo().isBlank()) {
            throw new BusinessException(ErrorCode.CHANNEL_UNAVAILABLE, "网关已受理原订单，请刷新支付状态或联系售后");
        }
        order.setPaymentUrl(null);
        order.setQrcodeUrl(null);
        return createPayment(order.getId(), order.getPaymentMethod(), order.getActualAmount(), device);
    }

    private static String requireConfig(Map<String, String> cfg, String field, String channelCode) {
        String value = cfg.get(field);
        if (value == null || value.isBlank()) {
            throw new BusinessException(ErrorCode.CHANNEL_UNAVAILABLE,
                    "支付渠道 [" + channelCode + "] 缺少必填配置项: " + field + "，请在后台「支付渠道管理」中完善配置");
        }
        return value;
    }
}
