package com.wellnessapp.service;

import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.stereotype.Component;

@Aspect
@Component
public class OperationMetrics {
    private static class Totals {
        final LongAdder calls = new LongAdder();
        final LongAdder failures = new LongAdder();
        final LongAdder nanos = new LongAdder();
        final LongAdder items = new LongAdder();
    }

    private final Map<String, Totals> operations = new ConcurrentHashMap<>();

    public void record(String operation, long start, boolean failed, int items) {
        var totals = operations.computeIfAbsent(operation, ignored -> new Totals());
        totals.calls.increment();
        totals.nanos.add(System.nanoTime() - start);
        if (failed) totals.failures.increment();
        totals.items.add(items);
    }

    @Around("@annotation(org.springframework.scheduling.annotation.Scheduled) || " +
            "execution(public * com.wellnessapp.service.ExpoPushClient.*(..)) || " +
            "execution(* com.wellnessapp.service.WebPushClient.send(..)) || " +
            "execution(* com.wellnessapp.service.PasswordResetMailService.send*(..)) || " +
            "execution(* com.wellnessapp.ai.GeminiFoodAnalysisClient.analyse(..)) || " +
            "execution(* com.wellnessapp.service.MediaStorageService.store(..)) || " +
            "execution(* com.wellnessapp.service.MediaStorageService.deleteObject(..)) || " +
            "execution(* com.wellnessapp.service.MediaCleanupService.runOnce(..)) || " +
            "execution(* com.wellnessapp.service.MealPostRetentionService.removeExpiredPosts(..))")
    public Object measure(ProceedingJoinPoint call) throws Throwable {
        long start = System.nanoTime();
        String name = call.getSignature().getDeclaringType().getSimpleName() + "." + call.getSignature().getName();
        boolean failed = true;
        int items = 0;
        try {
            Object result = call.proceed();
            if (result instanceof Integer count && call.getTarget() instanceof WebPushClient)
                failed = count >= 400;
            else {
                failed = false;
                if (result instanceof Integer count) items = count;
            }
            return result;
        } finally {
            record(name, start, failed, items);
        }
    }

    public Map<String, Object> snapshot() {
        var result = new TreeMap<String, Object>();
        operations.forEach((name, value) -> result.put(name, Map.of(
                "calls", value.calls.sum(), "failures", value.failures.sum(),
                "totalMillis", value.nanos.sum() / 1_000_000, "items", value.items.sum())));
        return result;
    }
}
