package com.airecharge.recharge;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.*;

import java.util.Optional;

public interface ProviderConfigs extends JpaRepository<ProviderConfig, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from ProviderConfig p where p.code=:code")
    Optional<ProviderConfig> lock(String code);
}
