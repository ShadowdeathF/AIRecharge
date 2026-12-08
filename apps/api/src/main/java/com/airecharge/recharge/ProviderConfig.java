package com.airecharge.recharge;

import jakarta.persistence.*;

import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Entity
@Table(name = "recharge_provider")
@Getter
@Setter
public class ProviderConfig {
    @Id private String code;
    private boolean enabled;
    private int pollSeconds = 10;
    private int timeoutSeconds = 30;
    private int concurrency = 1;
    private LocalDateTime lastCheckedAt;
    private LocalDateTime retryAfter;
}
