package com.airecharge.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration
public class JobSchedulers {
    @Bean("taskScheduler")
    public ThreadPoolTaskScheduler applicationScheduler() {
        return scheduler("application-jobs-");
    }

    @Bean("mailScheduler")
    public ThreadPoolTaskScheduler mailScheduler() {
        return scheduler("mail-outbox-");
    }

    private ThreadPoolTaskScheduler scheduler(String prefix) {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix(prefix);
        scheduler.setRemoveOnCancelPolicy(true);
        return scheduler;
    }
}
