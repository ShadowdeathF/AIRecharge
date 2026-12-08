package com.airecharge.invoice;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.util.*;

interface InvoiceRepository extends JpaRepository<InvoiceApplication, UUID> {
    Optional<InvoiceApplication> findByOrderId(UUID orderId);
    boolean existsByInvoiceNumber(String invoiceNumber);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from InvoiceApplication i where i.id = :id")
    Optional<InvoiceApplication> locked(@Param("id") UUID id);
    Page<InvoiceApplication> findByStatus(InvoiceApplication.Status status, Pageable page);
    Page<InvoiceApplication> findByUserId(UUID userId, Pageable page);

    @Query("""
        select o from Order o where o.userId = :userId and o.paidAt is not null
        and o.status in (com.airecharge.constant.OrderStatus.PAID, com.airecharge.constant.OrderStatus.DELIVERED)
        and o.orderType in (com.airecharge.constant.OrderType.DIRECT,com.airecharge.constant.OrderType.CART)
        and lower(o.paymentMethod) <> 'wallet' and coalesce(o.actualAmount,o.totalAmount) > 0
        and not exists (select i.id from InvoiceApplication i where i.orderId=o.id)
        order by o.paidAt desc, o.id desc
        """)
    Page<com.airecharge.entity.Order> eligible(@Param("userId") UUID userId,Pageable page);
}

interface InvoiceFileRepository extends JpaRepository<InvoiceFile, UUID> {}
interface InvoiceEventRepository extends JpaRepository<InvoiceEvent, UUID> {}
interface InvoiceProfileRepository extends JpaRepository<InvoiceProfile, UUID> {
    List<InvoiceProfile> findByUserIdOrderByCreatedAtDesc(UUID userId);
    Optional<InvoiceProfile> findByIdAndUserId(UUID id,UUID userId);
}
