package com.airecharge.config;

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

public final class AccountPasswordEncoder implements PasswordEncoder {
    private static final String LONG_PASSWORD_PREFIX = "{bcrypt-sha256}";
    private final BCryptPasswordEncoder bcrypt = new BCryptPasswordEncoder();
    private final boolean allowLegacyPlain;

    public AccountPasswordEncoder(boolean allowLegacyPlain) {
        this.allowLegacyPlain = allowLegacyPlain;
    }

    @Override
    public String encode(CharSequence raw) {
        byte[] bytes = raw.toString().getBytes(StandardCharsets.UTF_8);
        return bytes.length <= 72 ? bcrypt.encode(raw) : LONG_PASSWORD_PREFIX + bcrypt.encode(digest(bytes));
    }

    @Override
    public boolean matches(CharSequence raw, String stored) {
        if (raw == null || stored == null || stored.isEmpty()) return false;
        if (stored.startsWith(LONG_PASSWORD_PREFIX)) {
            return bcrypt.matches(digest(raw.toString().getBytes(StandardCharsets.UTF_8)), stored.substring(LONG_PASSWORD_PREFIX.length()));
        }
        if (stored.startsWith("$2")) return bcrypt.matches(raw, stored);
        return allowLegacyPlain && MessageDigest.isEqual(raw.toString().getBytes(StandardCharsets.UTF_8), stored.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public boolean upgradeEncoding(String stored) {
        if (stored.startsWith(LONG_PASSWORD_PREFIX)) return bcrypt.upgradeEncoding(stored.substring(LONG_PASSWORD_PREFIX.length()));
        return !stored.startsWith("$2") || bcrypt.upgradeEncoding(stored);
    }

    private static String digest(byte[] bytes) {
        try {
            return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
