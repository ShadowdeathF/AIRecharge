package com.airecharge.entity;

import com.airecharge.constant.CardKeyStatus;
import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "card_keys")
public class CardKey extends BaseEntity {

    @Column(nullable = false)
    private UUID productId;

    private UUID specId;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String content;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private CardKeyStatus status = CardKeyStatus.AVAILABLE;

    /** Non-null keys belong exclusively to this recharge supplier. */
    private String providerCode;

    @Column(unique=true,length=64)
    private String providerFingerprint;

    @PrePersist
    void fingerprint() {
        if (providerCode==null) return;
        try {
            byte[] digest=java.security.MessageDigest.getInstance("SHA-256")
                    .digest((providerCode+"\n"+content).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            providerFingerprint=java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private UUID orderId;

    private UUID orderItemId;

    private UUID importBatchId;

    private LocalDateTime soldAt;
}
