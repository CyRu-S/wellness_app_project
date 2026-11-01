package com.wellnessapp.service;

import org.springframework.stereotype.Component;
import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.util.*;

/** Read-only OS counters: heap alone does not represent the container's billed memory. */
@Component
public class RuntimeMemoryMetrics {
    public Map<String, Object> snapshot() {
        Map<String, Object> result = new LinkedHashMap<>();
        readResidentBytes(Path.of("/proc/self/status")).ifPresent(value -> result.put("processResidentBytes", value));
        readLong(Path.of("/sys/fs/cgroup/memory.current")).ifPresent(value -> result.put("containerMemoryBytes", value));
        readLong(Path.of("/sys/fs/cgroup/memory.max")).ifPresent(value -> result.put("containerMemoryLimitBytes", value));
        result.put("garbageCollectors", ManagementFactory.getGarbageCollectorMXBeans().stream().map(bean ->
                Map.of("name", bean.getName(), "collections", bean.getCollectionCount(), "timeMs", bean.getCollectionTime())).toList());
        return result;
    }

    static OptionalLong readResidentBytes(Path path) {
        try (var lines = Files.lines(path)) {
            return lines.filter(line -> line.startsWith("VmRSS:")).mapToLong(line ->
                    Long.parseLong(line.substring(6).trim().split("\\s+")[0]) * 1024).findFirst();
        } catch (Exception unavailable) { return OptionalLong.empty(); }
    }

    static OptionalLong readLong(Path path) {
        try { return OptionalLong.of(Long.parseLong(Files.readString(path).trim())); }
        catch (Exception unavailable) { return OptionalLong.empty(); }
    }
}
