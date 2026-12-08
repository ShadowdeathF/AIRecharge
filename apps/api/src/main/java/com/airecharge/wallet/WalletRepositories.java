package com.airecharge.wallet;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;
import java.util.UUID;

interface WalletRepository extends JpaRepository<UserWallet, UUID> {}

interface WalletLedgerRepository extends JpaRepository<WalletTransaction, UUID> {
    Optional<WalletTransaction> findByUserIdAndTransactionTypeAndBusinessOrderId(
            UUID user, String type, UUID business);

    Page<WalletTransaction> findByUserId(UUID user, Pageable page);

    @Query(
            "select count(k) from CardKey k where k.orderId=:orderId and k.status in "
                + "(com.airecharge.constant.CardKeyStatus.SOLD,com.airecharge.constant.CardKeyStatus.USED,com.airecharge.constant.CardKeyStatus.PROCESSING)")
    long issuedOrProcessingKeys(UUID orderId);
}

interface WalletRechargeRepository extends JpaRepository<WalletRechargeOrder, UUID> {
    @Query(
            "select r,o from WalletRechargeOrder r,Order o where r.orderId=o.id and r.userId=:user"
                + " order by o.createdAt desc")
    Page<Object[]> listUser(UUID user, Pageable page);

    @Query(
            "select r,o from WalletRechargeOrder r,Order o where r.orderId=o.id order by"
                + " o.createdAt desc")
    Page<Object[]> listAll(Pageable page);
}
