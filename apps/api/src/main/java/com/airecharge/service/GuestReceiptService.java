package com.airecharge.service;

import com.airecharge.entity.Order;
import com.airecharge.recharge.MailNotice;
import com.airecharge.recharge.MailNotices;
import com.airecharge.repository.OrderRepository;

import lombok.RequiredArgsConstructor;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Instant;
import java.util.*;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

@Service
@RequiredArgsConstructor
public class GuestReceiptService {
    private final OrderRepository orders;
    private final MailNotices notices;
    private final SecureRandom random = new SecureRandom();

    @Value("${jwt.secret}")
    private String signingKey;

    @Value("${mail.site-url:}")
    private String siteUrl;

    /** Commit the salt before SMTP can accept the message. Retries produce the same usable URL. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public String link(UUID orderId) {
        Order order = orders.findByIdForUpdate(orderId).orElseThrow();
        String url = siteUrl.replaceAll("/+$", "") + "/order/query?orderId=" + orderId;
        if (order.getUserId() != null) return url;
        URI base = URI.create(siteUrl);
        if (base.getHost() == null
                || base.getHost().equalsIgnoreCase("example.com")
                || base.getUserInfo() != null
                || base.getQuery() != null
                || base.getFragment() != null
                || !("https".equals(base.getScheme())
                        || ("http".equals(base.getScheme())
                                && Set.of("localhost", "127.0.0.1", "[::1]")
                                        .contains(base.getHost()))))
            throw new IllegalStateException("MAIL_SITE_URL 需要 HTTPS 或本机测试地址");
        if (order.getSessionToken() == null || order.getSessionToken().isBlank()) return url;
        String saltValue = order.getGuestReceiptSalt();
        if (saltValue == null) {
            byte[] salt = new byte[32];
            random.nextBytes(salt);
            saltValue = Base64.getUrlEncoder().withoutPadding().encodeToString(salt);
            if (orders.initializeGuestReceiptSalt(orderId, saltValue) != 1)
                throw new IllegalStateException("无法初始化订单收据");
        }
        return url + "#receipt=" + signature(orderId, saltValue);
    }

    public boolean matches(Order order, String receipt) {
        if (order.getUserId() != null
                || order.getGuestReceiptSalt() == null
                || receipt == null
                || !receipt.matches("[A-Za-z0-9_-]{43}")) return false;
        return MessageDigest.isEqual(
                signature(order.getId(), order.getGuestReceiptSalt())
                        .getBytes(StandardCharsets.US_ASCII),
                receipt.getBytes(StandardCharsets.US_ASCII));
    }

    private String signature(UUID orderId, String saltValue) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(signingKey.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] signature =
                    mac.doFinal(
                            ("guest-receipt-v1/" + orderId + "/" + saltValue)
                                    .getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(signature);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("收据签名不可用", e);
        }
    }

    @Transactional
    public void requestEmail(UUID orderId, String suppliedEmail) {
        if (suppliedEmail == null || suppliedEmail.isBlank() || suppliedEmail.length() > 254)
            return;
        var order = orders.findByIdForUpdate(orderId).orElse(null);
        if (order == null
                || order.getUserId() != null
                || order.getEmail() == null
                || !order.getEmail().equalsIgnoreCase(suppliedEmail.trim())) return;
        String event = "guest-receipt:" + orderId + ":" + Instant.now().getEpochSecond() / 3600;
        if (notices.existsByEventKey(event)) return;
        MailNotice notice = new MailNotice();
        notice.setEventKey(event);
        notice.setDeliveryOrderId(orderId);
        notices.save(notice);
    }
}
