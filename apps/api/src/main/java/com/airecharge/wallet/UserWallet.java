package com.airecharge.wallet;

import jakarta.persistence.*;

import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.Check;

import java.math.BigDecimal;
import java.util.UUID;

@Entity
@Table(name = "user_wallet")
@Check(constraints = "available_balance >= 0 and frozen_balance >= 0 and total_recharged >= 0 " +
        "and total_spent >= 0 and total_refunded >= 0")
@Getter
@Setter
public class UserWallet {
    @Id private UUID userId;

    @Column(nullable = false, precision = 18, scale = 2)
    private BigDecimal availableBalance = BigDecimal.ZERO;

    @Column(nullable = false, precision = 18, scale = 2)
    private BigDecimal frozenBalance = BigDecimal.ZERO;

    @Column(nullable = false, precision = 18, scale = 2)
    private BigDecimal totalRecharged = BigDecimal.ZERO;

    @Column(nullable = false, precision = 18, scale = 2)
    private BigDecimal totalSpent = BigDecimal.ZERO;

    @Column(nullable = false, precision = 18, scale = 2)
    private BigDecimal totalRefunded = BigDecimal.ZERO;

    @Column(nullable = false)
    private String status = "ACTIVE";
}
