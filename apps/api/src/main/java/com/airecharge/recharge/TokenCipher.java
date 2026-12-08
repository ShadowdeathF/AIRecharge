package com.airecharge.recharge;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

import javax.crypto.Cipher;
import javax.crypto.spec.*;

@Component
public class TokenCipher {
    private final byte[] key;
    private final SecureRandom random = new SecureRandom();

    public TokenCipher(@Value("${RECHARGE_TOKEN_KEY:}") String encoded) {
        key = encoded.isBlank() ? null : Base64.getDecoder().decode(encoded);
        if (key != null && key.length != 32)
            throw new IllegalArgumentException("RECHARGE_TOKEN_KEY 需要 32 字节 Base64 密钥");
    }

    boolean ready() {
        return key != null;
    }

    String seal(String text, String context) {
        if (text == null) return null;
        byte[] iv = new byte[12];
        random.nextBytes(iv);
        byte[] cipher =
                crypt(Cipher.ENCRYPT_MODE, iv, text.getBytes(StandardCharsets.UTF_8), context);
        return Base64.getEncoder()
                .encodeToString(
                        ByteBuffer.allocate(12 + cipher.length).put(iv).put(cipher).array());
    }

    String open(String sealed, String context) {
        if (sealed == null) return null;
        byte[] packed = Base64.getDecoder().decode(sealed);
        return new String(
                crypt(
                        Cipher.DECRYPT_MODE,
                        Arrays.copyOf(packed, 12),
                        Arrays.copyOfRange(packed, 12, packed.length),
                        context),
                StandardCharsets.UTF_8);
    }

    private byte[] crypt(int mode, byte[] iv, byte[] bytes, String context) {
        if (key == null) throw FulfillmentCatalog.bad("未配置查询凭证加密密钥");
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            cipher.updateAAD(context.getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(bytes);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("查询凭证不可用");
        }
    }
}
