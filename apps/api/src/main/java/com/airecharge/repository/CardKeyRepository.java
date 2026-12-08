package com.airecharge.repository;

import com.airecharge.constant.CardKeyStatus;
import com.airecharge.entity.CardKey;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface CardKeyRepository extends JpaRepository<CardKey, UUID>, org.springframework.data.jpa.repository.JpaSpecificationExecutor<CardKey> {

    @Query(value = "SELECT * FROM card_keys WHERE product_id = :productId " +
            "AND ((CAST(:specId AS uuid) IS NULL AND spec_id IS NULL) OR spec_id = CAST(:specId AS uuid)) " +
            "AND provider_code IS NULL AND status = 'AVAILABLE' ORDER BY created_at ASC LIMIT :count " +
            "FOR UPDATE SKIP LOCKED", nativeQuery = true)
    List<CardKey> findAndLockAvailable(@Param("productId") UUID productId,
                                       @Param("specId") UUID specId,
                                       @Param("count") int count);

    @Query(value = """
            SELECT * FROM card_keys WHERE product_id = :productId AND provider_code = :provider
            AND ((CAST(:specId AS uuid) IS NULL AND spec_id IS NULL) OR spec_id = CAST(:specId AS uuid))
            AND status = 'AVAILABLE' ORDER BY created_at, id LIMIT 1 FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<CardKey> lockRechargeKey(UUID productId, UUID specId, String provider);

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select k from CardKey k where k.id=:id")
    java.util.Optional<CardKey> lockKey(UUID id);

    @Query("select count(k) from CardKey k where k.productId=:productId and " +
           "((cast(:specId as uuid) is null and k.specId is null) or k.specId=:specId) and " +
           "((cast(:provider as string) is null and k.providerCode is null) or k.providerCode=:provider) and " +
           "k.status=com.airecharge.constant.CardKeyStatus.AVAILABLE")
    long availableFor(UUID productId, UUID specId, String provider);

    @Query("select k from CardKey k where k.orderId=:orderId and k.providerCode is null " +
           "and k.status=com.airecharge.constant.CardKeyStatus.SOLD and exists (select i.id from OrderItem i " +
           "where i.orderId=:orderId and i.id=k.orderItemId and (i.fulfillmentMode is null or i.fulfillmentMode='CDK_DELIVERY'))")
    List<CardKey> deliveredCustomerKeys(UUID orderId);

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
