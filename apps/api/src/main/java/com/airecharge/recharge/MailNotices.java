package com.airecharge.recharge;

import jakarta.persistence.LockModeType;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.*;

import java.time.LocalDateTime;
import java.util.*;

public interface MailNotices extends JpaRepository<MailNotice, UUID> {
    boolean existsByEventKey(String key);

    @Query("select n.id from MailNotice n where n.nextAttempt<=:now order by n.nextAttempt")
    List<UUID> due(LocalDateTime now, Pageable limit);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select n from MailNotice n where n.id=:id")
    Optional<MailNotice> lock(UUID id);
}
