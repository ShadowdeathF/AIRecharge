package com.airecharge.recharge;

import com.airecharge.entity.BaseEntity;

import jakarta.persistence.*;

import lombok.Getter;
import lombok.Setter;

import java.util.UUID;

@Getter
@Setter
@Entity
@Table(
        name = "recharge_task_log",
        indexes = @Index(name = "idx_recharge_log_task", columnList = "task_id"))
public class TaskLog extends BaseEntity {
    @Column(nullable = false)
    private UUID taskId;

    private String status;
    private String detail;
    private UUID actorId;
    private String requestId;
}
