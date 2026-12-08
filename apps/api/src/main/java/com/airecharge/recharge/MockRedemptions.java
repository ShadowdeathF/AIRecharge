package com.airecharge.recharge;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

interface MockRedemptions extends JpaRepository<MockRedemption, String> {
    Optional<MockRedemption> findFirstByCardDigestOrderByCreatedAtDesc(String hash);
}
