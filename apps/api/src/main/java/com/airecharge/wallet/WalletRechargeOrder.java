package com.airecharge.wallet;

import com.fasterxml.jackson.annotation.JsonIgnore;

import jakarta.persistence.*;

import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.util.UUID;

@Entity
@Table(name = "wallet_recharge_order")
@Getter
@Setter
public class WalletRechargeOrder {
    @Id private UUID orderId;

    @Column(nullable = false)
    private UUID userId;

    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal creditedAmount;

    @Column(nullable = false, precision = 8, scale = 6)
    private BigDecimal surchargeRate;

    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal surchargeAmount;

    @Column(nullable = false)
    private String invoiceType;

    @JsonIgnore
    @Column(nullable = false, columnDefinition = "TEXT")
    private String invoiceSnapshot;
}
