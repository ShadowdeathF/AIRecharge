package com.airecharge.recharge;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.*;

public interface TaskLogs extends JpaRepository<TaskLog, UUID> {
    List<TaskLog> findTop100ByTaskIdOrderByCreatedAtDesc(UUID taskId);
}
