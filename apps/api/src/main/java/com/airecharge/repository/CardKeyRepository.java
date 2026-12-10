package com.airecharge.repository;

import com.airecharge.constant.CardKeyStatus;
import com.airecharge.entity.CardKey;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface CardKeyRepository extends JpaRepository<CardKey, UUID>, org.springframework.data.jpa.repository.JpaSpecificationExecutor<CardKey> {

    String MATCHING_STOCK = "k.productId=:productId and " +
            "((:hasSpec=false and k.specId is null) or k.specId=:specId) and " +
            "((:hasProvider=false and k.providerCode is null) or k.providerCode=:provider) and " +
            "k.status=com.airecharge.constant.CardKeyStatus.AVAILABLE";

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "-2"))
    @Query("select k from CardKey k where " + MATCHING_STOCK + " order by k.createdAt,k.id")
    List<CardKey> lockAvailable(UUID productId, UUID specId, boolean hasSpec,
                               String provider, boolean hasProvider, Pageable limit);

    default List<CardKey> findAndLockAvailable(UUID productId, UUID specId, int count) {
        return lockAvailable(productId, specId, specId != null, null, false, PageRequest.of(0, count));
    }

    default List<CardKey> lockRechargeKey(UUID productId, UUID specId, String provider) {
        return lockAvailable(productId, specId, specId != null, provider, true, PageRequest.of(0, 1));
    }

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select k from CardKey k where k.id=:id")
    java.util.Optional<CardKey> lockKey(UUID id);

    @Query("select count(k) from CardKey k where " + MATCHING_STOCK)
    long countAvailable(UUID productId, UUID specId, boolean hasSpec, String provider, boolean hasProvider);

    default long availableFor(UUID productId, UUID specId, String provider) {
        return countAvailable(productId, specId, specId != null, provider, provider != null);
    }

    @Query("select k from CardKey k where k.orderId=:orderId and k.providerCode is null " +
           "and k.status=com.airecharge.constant.CardKeyStatus.SOLD and exists (select i.id from OrderItem i " +
           "where i.orderId=:orderId and i.id=k.orderItemId and (i.fulfillmentMode is null or i.fulfillmentMode='CDK_DELIVERY'))")
    List<CardKey> deliveredCustomerKeys(UUID orderId);

    interface OwnedCodeOrder {
        UUID getOrderId();
        String getProductTitle();
        String getSpecName();
    }

    @Query("select distinct k.orderId as orderId, i.productTitle as productTitle, i.specName as specName from CardKey k, Order o, OrderItem i " +
            "where k.content=:code and k.providerCode is null and k.status=com.airecharge.constant.CardKeyStatus.SOLD " +
            "and o.id=k.orderId and o.userId=:userId and o.status=com.airecharge.constant.OrderStatus.DELIVERED " +
            "and i.id=k.orderItemId and i.orderId=o.id and (i.fulfillmentMode is null or i.fulfillmentMode='CDK_DELIVERY')")
    List<OwnedCodeOrder> ownedCodeOrders(UUID userId, String code, Pageable limit);

    long countByProductIdAndStatus(UUID productId, CardKeyStatus status);

    long countByProductIdAndSpecIdAndStatus(UUID productId, UUID specId, CardKeyStatus status);

    long countByProductIdAndSpecIdIsNullAndStatus(UUID productId, CardKeyStatus status);

    List<CardKey> findByOrderId(UUID orderId);
    List<CardKey> findByImportBatchId(UUID batchId);

    boolean existsByProviderCodeAndContent(String providerCode,String content);

    boolean existsByContentAndProductId(String content, UUID productId);

    @Query("SELECT CASE WHEN COUNT(ck) > 0 THEN true ELSE false END FROM CardKey ck " +
            "WHERE ck.content = :content AND ck.productId = :productId " +
            "AND ((:specId IS NULL AND ck.specId IS NULL) OR ck.specId = :specId)")
    boolean existsByContentAndProductIdAndSpecId(@Param("content") String content,
                                                 @Param("productId") UUID productId,
                                                 @Param("specId") UUID specId);

    @Query("SELECT COUNT(ck) FROM CardKey ck WHERE ck.productId = :productId " +
            "AND ((:specId IS NULL AND ck.specId IS NULL) OR ck.specId = :specId) " +
            "AND ck.status <> :excludeStatus")
    long countByProductIdAndSpecIdExcludingStatus(@Param("productId") UUID productId,
                                                   @Param("specId") UUID specId,
                                                   @Param("excludeStatus") CardKeyStatus excludeStatus);

    @Query("SELECT ck FROM CardKey ck WHERE ck.productId = :productId " +
            "AND ((:specId IS NULL AND ck.specId IS NULL) OR ck.specId = :specId) " +
            "ORDER BY ck.createdAt DESC")
    Page<CardKey> findByProductIdAndOptionalSpecId(@Param("productId") UUID productId,
                                                    @Param("specId") UUID specId,
                                                    Pageable pageable);

    @Query("SELECT ck.status, COUNT(ck) FROM CardKey ck " +
            "WHERE ck.productId = :productId AND ((:specId IS NULL AND ck.specId IS NULL) OR ck.specId = :specId) " +
            "GROUP BY ck.status")
    List<Object[]> countByProductIdAndSpecIdGroupByStatus(@Param("productId") UUID productId,
                                                          @Param("specId") UUID specId);

    @Modifying
    @Query("UPDATE CardKey ck SET ck.status = :newStatus " +
            "WHERE ck.productId = :productId " +
            "AND ((:specId IS NULL AND ck.specId IS NULL) OR ck.specId = :specId) " +
            "AND ck.status = :oldStatus")
    int updateStatusByProductIdAndSpecId(@Param("productId") UUID productId,
                                         @Param("specId") UUID specId,
                                         @Param("oldStatus") CardKeyStatus oldStatus,
                                         @Param("newStatus") CardKeyStatus newStatus);
}
