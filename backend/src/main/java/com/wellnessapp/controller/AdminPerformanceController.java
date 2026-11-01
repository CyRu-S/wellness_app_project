package com.wellnessapp.controller;

import com.zaxxer.hikari.HikariDataSource;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.CacheManager;
import org.springframework.cache.caffeine.CaffeineCache;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import javax.sql.DataSource;
import java.lang.management.ManagementFactory;
import java.util.*;

/** Operational counters only. SecurityConfig restricts /api/admin/** to admins. */
@RestController @RequestMapping("/api/admin/performance") @RequiredArgsConstructor
public class AdminPerformanceController {
    private final DataSource dataSource;
    private final CacheManager cacheManager;
    private final com.wellnessapp.service.RuntimeMemoryMetrics runtimeMemory;

    @GetMapping
    public ResponseEntity<Map<String, Object>> metrics() {
        var memory = ManagementFactory.getMemoryMXBean();
        var heap = memory.getHeapMemoryUsage();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("heap", Map.of("usedBytes", heap.getUsed(), "committedBytes", heap.getCommitted(), "maxBytes", heap.getMax()));
        result.put("nonHeapUsedBytes", memory.getNonHeapMemoryUsage().getUsed());
        result.put("threads", ManagementFactory.getThreadMXBean().getThreadCount());
        result.put("uptimeMs", ManagementFactory.getRuntimeMXBean().getUptime());
        result.putAll(runtimeMemory.snapshot());
        if (dataSource instanceof HikariDataSource pool && pool.getHikariPoolMXBean() != null) {
            var stats = pool.getHikariPoolMXBean();
            result.put("databasePool", Map.of("active", stats.getActiveConnections(), "idle", stats.getIdleConnections(),
                    "waiting", stats.getThreadsAwaitingConnection(), "maximum", pool.getMaximumPoolSize()));
        }
        Map<String, Object> caches = new LinkedHashMap<>();
        for (String name : cacheManager.getCacheNames()) {
            if (cacheManager.getCache(name) instanceof CaffeineCache cache) {
                var stats = cache.getNativeCache().stats();
                caches.put(name, Map.of("entries", cache.getNativeCache().estimatedSize(), "hits", stats.hitCount(),
                        "misses", stats.missCount(), "loads", stats.loadSuccessCount(), "loadFailures", stats.loadFailureCount()));
            }
        }
        result.put("caches", caches);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }
}
