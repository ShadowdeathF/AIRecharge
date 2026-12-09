package com.airecharge.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.airecharge.constant.ErrorCode;
import com.airecharge.entity.PaymentChannel;
import com.airecharge.exception.BusinessException;
import com.airecharge.repository.PaymentChannelRepository;
import com.airecharge.service.AdminPaymentChannelService;
import com.airecharge.service.AlipayGateway;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Service
@RequiredArgsConstructor
public class AdminPaymentChannelServiceImpl implements AdminPaymentChannelService {

    private final PaymentChannelRepository paymentChannelRepository;
    private final ObjectMapper objectMapper;
    private final AlipayGateway alipay;

    @Override
    public List<?> listChannels() {
        return paymentChannelRepository.findByIsDeletedOrderBySortOrderAsc(0).stream()
                .filter(c -> !"usdt".equalsIgnoreCase(c.getProviderType()) && !c.getChannelCode().toLowerCase().startsWith("usdt"))
                .map(this::toMap).toList();
    }

    @Override
    @Transactional
    public void createChannel(Map<String, Object> req) {
        if ("usdt".equalsIgnoreCase(String.valueOf(req.get("provider_type")))
                || String.valueOf(req.get("channel_code")).toLowerCase().startsWith("usdt")) {
            throw new BusinessException(ErrorCode.CHANNEL_UNAVAILABLE, "该支付渠道已移除");
        }
        PaymentChannel channel = new PaymentChannel();
        channel.setChannelCode((String) req.get("channel_code"));
        channel.setChannelName((String) req.get("channel_name"));
        if (req.containsKey("provider_type")) {
            channel.setProviderType((String) req.get("provider_type"));
        }
        if (req.containsKey("config_data")) {
            channel.setConfigData(serializeConfigData(req.get("config_data")));
        }
        if (req.containsKey("is_enabled")) channel.setEnabled((boolean) req.get("is_enabled"));
        if (req.containsKey("fee_rate")) channel.setFeeRate(feeRate(req.get("fee_rate")));
        if (req.containsKey("sort_order")) channel.setSortOrder(((Number) req.get("sort_order")).intValue());
        validateNativeAlipay(channel);
        paymentChannelRepository.save(channel);
    }

    @Override
    @Transactional
    public void updateChannel(UUID id, Map<String, Object> req) {
        PaymentChannel channel = paymentChannelRepository.lockForEdit(id)
                .filter(c -> c.getIsDeleted() == 0)
                .filter(c -> !"usdt".equalsIgnoreCase(c.getProviderType()) && !c.getChannelCode().toLowerCase().startsWith("usdt"))
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "支付渠道不存在"));
        if (req.containsKey("channel_name")) channel.setChannelName((String) req.get("channel_name"));
        if (req.containsKey("config_data")) {
            String config = mergeConfigData(req.get("config_data"), channel.getConfigData());
            if (!Objects.equals(deserializeConfigData(config), deserializeConfigData(channel.getConfigData()))) {
                channel.setConfigData(config);
                channel.setEpayRevisionId(null);
            }
        }
        if (req.containsKey("is_enabled")) channel.setEnabled((boolean) req.get("is_enabled"));
        if (req.containsKey("fee_rate")) channel.setFeeRate(feeRate(req.get("fee_rate")));
        if (req.containsKey("sort_order")) channel.setSortOrder(((Number) req.get("sort_order")).intValue());
        validateNativeAlipay(channel);
        paymentChannelRepository.save(channel);
    }

    @Override
    @Transactional
    public void deleteChannel(UUID id) {
        PaymentChannel channel = paymentChannelRepository.lockForEdit(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "支付渠道不存在"));
        channel.setIsDeleted(1);
        paymentChannelRepository.save(channel);
    }

    private void validateNativeAlipay(PaymentChannel channel) {
        if (!AlipayGateway.PROVIDER.equals(channel.getProviderType())) return;
        if (!"alipay".equals(channel.getChannelCode()))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "支付宝直连渠道编码必须为 alipay");
        var cfg = deserializeConfigData(channel.getConfigData());
        String profile = cfg == null ? "" : Objects.toString(cfg.get("profile"), "").trim();
        if (channel.isEnabled()) alipay.profile(profile);
        String normalized = serializeConfigData(Map.of("profile", profile));
        if (!normalized.equals(channel.getConfigData())) {
            channel.setConfigData(normalized);
            channel.setEpayRevisionId(null);
        }
    }

    private java.math.BigDecimal feeRate(Object raw) {
        try {
            var rate = new java.math.BigDecimal(raw.toString()).setScale(6, java.math.RoundingMode.UNNECESSARY);
            if (rate.signum() >= 0 && rate.compareTo(java.math.BigDecimal.ONE) <= 0) return rate;
        } catch (RuntimeException invalid) {
            // Report the same validation error for malformed and out-of-range rates.
        }
        throw new BusinessException(ErrorCode.BAD_REQUEST, "费率应为 0 至 1 之间的小数，最多六位小数");
    }

    /** 需要在 API 响应中脱敏的敏感字段名 */
    private static final Set<String> SENSITIVE_KEYS = Set.of(
            "api_token", "key", "secret", "password", "private_key", "api_v3_key"
    );

    private Map<String, Object> toMap(PaymentChannel c) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", c.getId());
        map.put("channel_code", c.getChannelCode());
        map.put("channel_name", c.getChannelName());
        map.put("provider_type", c.getProviderType());
        map.put("config_data", maskSensitiveConfigData(deserializeConfigData(c.getConfigData())));
        map.put("is_enabled", c.isEnabled());
        map.put("fee_rate", c.getFeeRate());
        map.put("sort_order", c.getSortOrder());
        map.put("created_at", c.getCreatedAt());
        return map;
    }

    /**
     * 对 configData 中的敏感字段进行脱敏处理，前端仅显示部分字符。
     */
    private Map<String, Object> maskSensitiveConfigData(Map<String, Object> configData) {
        if (configData == null) return null;
        Map<String, Object> masked = new LinkedHashMap<>(configData);
        for (String sensitiveKey : SENSITIVE_KEYS) {
            if (masked.containsKey(sensitiveKey)) {
                Object val = masked.get(sensitiveKey);
                if (val instanceof String s && !s.isEmpty()) {
                    masked.put(sensitiveKey, "****");
                }
            }
        }
        return masked;
    }

    /**
     * 合并新配置与旧配置：对敏感字段，如果新值包含掩码标记 (****)，
     * 则保留数据库中的原始值，防止管理员编辑渠道时将脱敏值覆写回数据库。
     */
    @SuppressWarnings("unchecked")
    private String mergeConfigData(Object newConfigData, String existingConfigDataJson) {
        if (newConfigData == null) return null;

        Map<String, Object> newConfig;
        if (newConfigData instanceof Map<?, ?> m) {
            newConfig = new LinkedHashMap<>((Map<String, Object>) m);
        } else if (newConfigData instanceof String s) {
            Map<String, Object> parsed = deserializeConfigData(s);
            if (parsed == null) return s;
            newConfig = new LinkedHashMap<>(parsed);
        } else {
            return serializeConfigData(newConfigData);
        }

        Map<String, Object> oldConfig = deserializeConfigData(existingConfigDataJson);
        if (oldConfig != null) {
            for (String sensitiveKey : SENSITIVE_KEYS) {
                Object newVal = newConfig.get(sensitiveKey);
                if (newVal == null || "****".equals(newVal) || "".equals(newVal)) {
                    Object oldVal = oldConfig.get(sensitiveKey);
                    if (oldVal != null) {
                        newConfig.put(sensitiveKey, oldVal);
                    }
                }
            }
        }

        return serializeConfigData(newConfig);
    }

    private String serializeConfigData(Object configData) {
        if (configData == null) return null;
        if (configData instanceof String s) return s;
        try {
            return objectMapper.writeValueAsString(configData);
        } catch (JsonProcessingException e) {
            return configData.toString();
        }
    }

    private Map<String, Object> deserializeConfigData(String configData) {
        if (configData == null || configData.isBlank()) return null;
        try {
            return objectMapper.readValue(configData, new TypeReference<>() {});
        } catch (JsonProcessingException e) {
            return null;
        }
    }
}
