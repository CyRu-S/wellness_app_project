package com.wellnessapp.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import java.lang.management.ManagementFactory;

@Slf4j @Component @RequiredArgsConstructor
@ConditionalOnProperty(name = {"app.schedulers.enabled", "app.memory-report.enabled"}, havingValue = "true", matchIfMissing = true)
public class RuntimeMemoryReporter {
    private final RuntimeMemoryMetrics metrics;

    @Scheduled(initialDelay = 60000, fixedDelayString = "${app.memory-report.interval-ms:300000}", scheduler = "taskScheduler")
    public void report() {
        var heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        log.info("Runtime memory heapUsedBytes={} heapCommittedBytes={} heapMaxBytes={} nonHeapUsedBytes={} threads={} os={}",
                heap.getUsed(), heap.getCommitted(), heap.getMax(), ManagementFactory.getMemoryMXBean().getNonHeapMemoryUsage().getUsed(),
                ManagementFactory.getThreadMXBean().getThreadCount(), metrics.snapshot());
    }
}
