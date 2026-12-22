package com.wellnessapp.service;

import jakarta.annotation.PreDestroy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

/** Small invalidation signals only; account data still uses authorized REST reads. */
@Service
public class LiveUpdateService {
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.cache.CacheManager readCaches;

    private void invalidateReadCaches() {
        if (readCaches != null) for (String name : readCaches.getCacheNames()) {
            var cache = readCaches.getCache(name);
            if (cache != null) cache.clear();
        }
    }

    private record Client(String account, SseEmitter emitter) {}
    private final Map<UUID, Client> clients = new ConcurrentHashMap<>();
    private final AtomicLong revision = new AtomicLong(System.currentTimeMillis());
    public record Change(long revision, Set<String> tags) {}
    private final Set<String> pendingTags = new HashSet<>();
    private boolean pending;
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(task -> {
        var thread = new Thread(task, "live-updates"); thread.setDaemon(true); return thread;
    });

    public LiveUpdateService() {
        // Keep intermediaries from buffering and detect disconnected clients;
        // heartbeats never ask a client to fetch page data.
        executor.scheduleWithFixedDelay(() -> clients.forEach((id, client) -> send(id, client,
                SseEmitter.event().comment("keepalive"))), 20, 20, TimeUnit.SECONDS);
    }

    public synchronized SseEmitter subscribe(String account) {
        if (clients.size() >= 512 || clients.values().stream().filter(client -> client.account().equals(account)).count() >= 5)
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many live connections");
        var id = UUID.randomUUID();
        var emitter = new SseEmitter(300_000L);
        var client = new Client(account, emitter);
        clients.put(id, client);
        emitter.onCompletion(() -> clients.remove(id));
        emitter.onTimeout(() -> { clients.remove(id); emitter.complete(); });
        emitter.onError(error -> clients.remove(id));
        send(id, client, SseEmitter.event().name("ready").data(Long.toString(revision.get())));
        return emitter;
    }

    public void changed() {
        changed(Set.of("*"));
    }

    public void changed(Set<String> tags) {
        invalidateReadCaches();
        revision.incrementAndGet();
        if (clients.isEmpty()) return;
        synchronized (pendingTags) {
            pendingTags.addAll(tags);
            if (pending) return;
            pending = true;
            executor.schedule(() -> {
                Change change;
                synchronized (pendingTags) {
                    change = new Change(revision.incrementAndGet(), Set.copyOf(pendingTags));
                    pendingTags.clear();
                    pending = false;
                }
                clients.forEach((id, client) -> send(id, client,
                        SseEmitter.event().name("changed").data(change)));
            }, 1500, TimeUnit.MILLISECONDS);
        }
    }

    public void changedAfterCommit(String account) {
        Runnable signal = () -> {
            long next = revision.incrementAndGet();
            clients.forEach((id, client) -> {
                if (client.account().equalsIgnoreCase(account)) send(id, client,
                        SseEmitter.event().name("changed").data(new Change(next, Set.of("notifications"))));
            });
        };
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override public void afterCommit() { signal.run(); }
                    });
        } else signal.run();
    }

    public void changedAfterCommit() {
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override public void afterCommit() { changed(); }
                    });
        } else changed();
    }

    private void send(UUID id, Client client, SseEmitter.SseEventBuilder event) {
        try { client.emitter().send(event); }
        catch (Exception error) {
            clients.remove(id);
            // A disconnected servlet may already have completed its async context.
            // Its cleanup must allow broadcasts to reach the remaining clients.
            try { client.emitter().complete(); } catch (RuntimeException ignored) { }
        }
    }

    @PreDestroy public void close() {
        executor.shutdownNow();
        clients.values().forEach(client -> client.emitter().complete());
        clients.clear();
    }
}
