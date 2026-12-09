package com.airecharge.repository;

import com.airecharge.entity.PaymentChannel;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import jakarta.persistence.LockModeType;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PaymentChannelRepository extends JpaRepository<PaymentChannel, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from PaymentChannel c where c.channelCode=:code and c.enabled=true and c.isDeleted=0")
    Optional<PaymentChannel> lockForCheckout(String code);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from PaymentChannel c where c.id=:id and c.isDeleted=0")
    Optional<PaymentChannel> lockForEdit(UUID id);

    List<PaymentChannel> findByIsDeletedOrderBySortOrderAsc(int isDeleted);

    List<PaymentChannel> findByEnabledAndIsDeletedOrderBySortOrderAsc(boolean enabled, int isDeleted);

    Optional<PaymentChannel> findByChannelCodeAndIsDeleted(String channelCode, int isDeleted);

    Optional<PaymentChannel> findByChannelCodeAndProviderTypeAndIsDeleted(String channelCode, String providerType, int isDeleted);
}
