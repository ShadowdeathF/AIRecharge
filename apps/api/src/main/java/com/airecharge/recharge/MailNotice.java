package com.airecharge.recharge;

import com.airecharge.entity.BaseEntity;

import jakarta.persistence.*;

import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(
        name = "recharge_notification",
        indexes = @Index(name = "idx_notice_due", columnList = "next_attempt"))
@Getter
@Setter
public class MailNotice extends BaseEntity {
    @Column(unique = true, nullable = false)
    private String eventKey;

    private String recipient;
    private String subject;

    @Column(columnDefinition = "text")
    private String body;

    private UUID deliveryOrderId;
    private int attempts;
    private LocalDateTime nextAttempt = LocalDateTime.now();
    private LocalDateTime sentAt;
}
