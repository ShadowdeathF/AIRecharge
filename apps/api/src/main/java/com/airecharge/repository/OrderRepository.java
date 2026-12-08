package com.airecharge.repository;

import com.airecharge.constant.OrderStatus;
import com.airecharge.constant.OrderType;
import com.airecharge.entity.Order;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OrderRepository extends JpaRepository<Order, UUID> {

    @Query("""
            select o.id from Order o where o.status=com.airecharge.constant.OrderStatus.PAID
            and (o.fulfillmentCheckAt is null or o.fulfillmentCheckAt<=:now)
            and exists(select i.id from OrderItem i where i.orderId=o.id and i.fulfillmentMode is not null)
            order by o.fulfillmentCheckAt asc nulls first,o.createdAt
            """)
    List<UUID> readyForFulfillment(LocalDateTime now, Pageable limit);

    @org.springframework.data.jpa.repository.Modifying
    @Query(value="update orders set guest_receipt_salt=:salt where id=:id and guest_receipt_salt is null",nativeQuery=true)
    int initializeGuestReceiptSalt(UUID id,String salt);

    Optional<Order> findByIdempotencyKey(String idempotencyKey);


    Page<Order> findByUserIdOrderByCreatedAtDesc(UUID userId, Pageable pageable);

    Page<Order> findByUserIdAndStatusOrderByCreatedAtDesc(UUID userId, OrderStatus status, Pageable pageable);

    @Query("select o from Order o where o.userId=:owner and exists (select t.id from RechargeTask t where t.orderId=o.id and t.status in :states) order by o.createdAt desc")
    Page<Order> findMyFulfillmentOrders(@Param("owner") UUID owner, @Param("states") List<String> states, Pageable pageable);

    List<Order> findByEmailInOrderByCreatedAtDesc(List<String> emails);

    List<Order> findByIdIn(List<UUID> ids);

    @Query("SELECT o FROM Order o WHERE o.status = com.airecharge.constant.OrderStatus.PENDING AND o.expiresAt < :now")
    List<Order> findExpiredOrders(@Param("now") LocalDateTime now);

    @org.springframework.data.jpa.repository.Modifying
    @Query("update Order o set o.status=com.airecharge.constant.OrderStatus.EXPIRED where o.status=com.airecharge.constant.OrderStatus.PENDING and o.expiresAt<=:now")
    int expirePending(@Param("now") LocalDateTime now);

    long countByUserIdAndStatus(UUID userId, OrderStatus status);

    long countByClientIpAndStatus(String clientIp, OrderStatus status);

    long countByEmailAndStatus(String email, OrderStatus status);

    /** 悲观写锁：SELECT ... FOR UPDATE，用于防止并发发货等竞态条件 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM Order o WHERE o.id = :id")
    Optional<Order> findByIdForUpdate(@Param("id") UUID id);

    @Query("SELECT o FROM Order o WHERE o.riskFlagged = true ORDER BY o.createdAt DESC")
    Page<Order> findRiskFlaggedOrders(Pageable pageable);

    // Shared by paid-product dashboards and the finance ledger. Wallet purchases enter after fulfillment.
    String REPORTABLE_SALE = "o.orderType <> com.airecharge.constant.OrderType.WALLET_RECHARGE "
            + "and (o.paymentMethod is null or o.paymentMethod <> 'mock') "
            + "and (o.status = com.airecharge.constant.OrderStatus.DELIVERED or "
            + "(o.status = com.airecharge.constant.OrderStatus.PAID and (o.paymentMethod is null or o.paymentMethod <> 'wallet')))";

    @Query("select o from Order o where " + REPORTABLE_SALE + " and o.paidAt >= :start and o.paidAt < :end")
    List<Order> paidProductOrders(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    // Dashboard aggregate queries
    @Query("SELECT COALESCE(SUM(o.actualAmount), 0) FROM Order o WHERE " + REPORTABLE_SALE + " AND o.paidAt >= :since")
    BigDecimal sumSalesSince(@Param("since") LocalDateTime since);

    @Query("SELECT COUNT(o) FROM Order o WHERE " + REPORTABLE_SALE + " AND o.paidAt >= :since")
    long countPaidOrdersSince(@Param("since") LocalDateTime since);

    @Query("SELECT COUNT(o) FROM Order o WHERE " + REPORTABLE_SALE)
    long countTotalPaidOrders();

    long count();

    // 管理后台订单列表 — 无搜索词
    @Query("SELECT o FROM Order o WHERE " +
            "(:status IS NULL OR o.status = :status) " +
            "AND (:orderType IS NULL OR o.orderType = :orderType) " +
            "AND (:paymentMethod IS NULL OR o.paymentMethod = :paymentMethod) " +
            "AND (:isRiskFlagged IS NULL OR o.riskFlagged = :isRiskFlagged) " +
            "ORDER BY o.createdAt DESC")
    Page<Order> findAdminOrders(@Param("status") OrderStatus status,
                                @Param("orderType") OrderType orderType,
                                @Param("paymentMethod") String paymentMethod,
                                @Param("isRiskFlagged") Boolean isRiskFlagged,
                                Pageable pageable);

    // 管理后台订单列表 — 带搜索词（按订单ID、邮箱或商品名称搜索，keyword 保证非 null）
    @Query("SELECT DISTINCT o FROM Order o LEFT JOIN OrderItem oi ON oi.orderId = o.id WHERE " +
            "(:status IS NULL OR o.status = :status) " +
            "AND (:orderType IS NULL OR o.orderType = :orderType) " +
            "AND (:paymentMethod IS NULL OR o.paymentMethod = :paymentMethod) " +
            "AND (:isRiskFlagged IS NULL OR o.riskFlagged = :isRiskFlagged) " +
            "AND (str(o.id) LIKE :keywordPattern OR o.email LIKE :keywordPattern OR oi.productTitle LIKE :keywordPattern) " +
            "ORDER BY o.createdAt DESC")
    Page<Order> findAdminOrdersByKeyword(@Param("status") OrderStatus status,
                                         @Param("orderType") OrderType orderType,
                                         @Param("paymentMethod") String paymentMethod,
                                         @Param("isRiskFlagged") Boolean isRiskFlagged,
                                         @Param("keywordPattern") String keywordPattern,
                                         Pageable pageable);
}
