package com.airecharge.recharge;

import jakarta.persistence.*;

import lombok.Getter;
import lombok.Setter;

@Entity
@Table(name = "recharge_mock_redemption")
@Getter
@Setter
class MockRedemption {
    @Id private String requestKey;

    @Column(nullable = false)
    private String cardDigest;

    @Column(nullable = false)
    private String ticketDigest;

    private String plan;
    @org.hibernate.annotations.CreationTimestamp private java.time.Instant createdAt;
    private int polls;
    private java.time.Instant verificationExpires;
    private boolean verificationConfirmed;
}
