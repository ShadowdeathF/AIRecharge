package com.airecharge.wallet;

import com.airecharge.entity.BaseEntity;

import jakarta.persistence.*;

import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.Check;

import java.math.BigDecimal;
import java.util.UUID;

@Entity
@Table(
        name = "wallet_transaction",
        uniqueConstraints =
                @UniqueConstraint(
                        columnNames = {"user_id", "transaction_type", "business_order_id"}))
@Check(constraints = "amount <> 0 and balance_before + amount = balance_after and balance_after >= 0 and frozen_after >= 0")
@Getter
@Setter
public class WalletTransaction extends BaseEntity {
    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "transaction_type", nullable = false)
    private String transactionType;

    @Column(name = "business_order_id", nullable = false)
    private UUID businessOrderId;

    @Column(nullable = false, precision = 18, scale = 2)
    private BigDecimal amount;

    @Column(nullable = false, precision = 18, scale = 2)
    private BigDecimal balanceBefore;

    @Column(nullable = false, precision = 18, scale = 2)
    private BigDecimal balanceAfter;

    @Column(nullable = false, precision = 18, scale = 2)
    private BigDecimal frozenBefore;

    @Column(nullable = false, precision = 18, scale = 2)
    private BigDecimal frozenAfter;

    private UUID actorId;

    @Column(length = 500)
    private String remark;

    public UUID getTransactionNo() {
        return getId();
    }

    public String getCurrency() {
        return "CNY";
    }

    public String getStatus() {
        return "POSTED";
    }
}
