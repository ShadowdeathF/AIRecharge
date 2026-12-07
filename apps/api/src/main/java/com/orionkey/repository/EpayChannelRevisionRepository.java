package com.orionkey.repository;

import com.orionkey.entity.EpayChannelRevision;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.UUID;

public interface EpayChannelRevisionRepository extends JpaRepository<EpayChannelRevision, UUID> {}
