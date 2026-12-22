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
    private final org.springframework.jdbc.core.JdbcTemplate database;
    private final com.wellnessapp.service.OperationMetrics operations;
    private final CacheManager cacheManager;
    private final com.wellnessapp.service.MediaStorageService media;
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
        result.put("photoCache", media.photoCacheStats());
        result.put("operations", operations.snapshot());
        result.put("media", database.queryForMap("""
                SELECT COALESCE(SUM(byte_size + COALESCE(thumbnail_size, 0)), 0) AS tracked_object_bytes,
                       (SELECT COUNT(*) FROM media_deletion_tasks WHERE status IN ('PENDING','CLAIMED')) AS outstanding_deletions
                FROM media_assets WHERE backend='S3' AND state <> 'DELETED'
                """));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }
}
