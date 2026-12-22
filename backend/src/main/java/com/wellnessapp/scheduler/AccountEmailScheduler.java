package com.wellnessapp.scheduler;

import com.wellnessapp.service.AccountEmailOutbox;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = {"app.schedulers.enabled", "app.mail.enabled"}, havingValue = "true")
public class AccountEmailScheduler {
    private final AccountEmailOutbox outbox;

    @Scheduled(fixedDelayString = "${app.mail.retry-poll-ms:15000}", scheduler = "accountEmailTaskScheduler")
    public void retry() {
        for (int i = 0; i < 5 && !Thread.currentThread().isInterrupted(); i++) {
            if (!outbox.deliver(null)) return;
        }
    }
}
