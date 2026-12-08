package com.airecharge.utils;

import java.net.URI;

public final class PaymentLinks {
    private PaymentLinks() {}

    public static String safe(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            URI uri = URI.create(value);
            if (uri.getRawUserInfo() != null || uri.getRawFragment() != null || uri.getHost() == null) return null;
            if ("https".equalsIgnoreCase(uri.getScheme())) return value;
            if (uri.getPort() != -1 || uri.getRawQuery() == null || uri.getRawQuery().isEmpty()) return null;
            boolean wechat = "weixin".equals(uri.getScheme()) && "wxpay".equals(uri.getHost()) && "/bizpayurl".equals(uri.getRawPath());
            boolean alipay = "alipays".equals(uri.getScheme()) && "platformapi".equals(uri.getHost()) && "/startapp".equals(uri.getRawPath());
            return wechat || alipay ? value : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }
}
