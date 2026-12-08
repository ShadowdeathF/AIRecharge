package com.airecharge.recharge;

import com.airecharge.entity.BaseEntity;

import jakarta.persistence.*;

import lombok.Getter;
import lombok.Setter;

import java.time.*;
import java.util.UUID;

@Entity
@Getter
@Setter
@Table(
        name = "recharge_task",
        uniqueConstraints = @UniqueConstraint(columnNames = {"order_item_id", "unit_no"}),
        indexes = {
            @Index(name = "idx_recharge_due", columnList = "next_poll"),
            @Index(name = "idx_recharge_order", columnList = "order_id")
        })
public class RechargeTask extends BaseEntity {
    @Column(nullable = false)
    private UUID orderId;

    @Column(nullable = false)
    private UUID orderItemId;

    private int unitNo;
    private UUID userId;
    private UUID productId;
    private UUID specId;
    private String productTitle;
    private String specName;
    private String mode;
    private String providerCode;
    private String plan;
    private UUID cardId;

    @Column(unique = true, nullable = false)
    private String requestKey;

    private String upstreamId;

    @Column(columnDefinition = "text")
    private String sealedResult;

    private boolean submissionStarted;
    private boolean submissionRateLimited;
    private String status;
    private String upstreamPaymentState = "unknown";
    private String entitlementState = "unknown";
    private String maskedAccount;
    @Embedded private EligibilityChecks eligibilityChecks;
    private int authorizationAttempt;
    private String qualificationState = "UNCHECKED";

    @Column(columnDefinition = "text")
    private String sealedPreflight;

    private LocalDateTime preflightExpires;
    private Integer progress;
    private String failureMessage;
    private String requestId;

    @Column(columnDefinition = "text")
    private String sealedVerification;

    private Instant verificationExpiresAt;
    private int retryCount;
    private LocalDateTime nextPoll;
    private LocalDateTime completedAt;
}
