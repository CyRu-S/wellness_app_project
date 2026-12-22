package com.wellnessapp.security;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class AuthThrottle {
    private final Cache<String, AtomicInteger> accounts = Caffeine.newBuilder()
            .maximumSize(2048).expireAfterWrite(Duration.ofMinutes(1)).build();
    private final Cache<String, AtomicInteger> peers = Caffeine.newBuilder()
            .maximumSize(512).expireAfterWrite(Duration.ofMinutes(1)).build();

    public boolean admitPeer(String peer) {
        // The servlet peer may represent a shared proxy. Ignore client-supplied IP headers.
        return peers.get(peer, ignored -> new AtomicInteger()).incrementAndGet() <= 180;
    }

    public void check(String action, String email) {
        int limit = switch (action) {
            case "login" -> 12;
            case "verify", "reset" -> 6;
            default -> 4;
        };
        String key = action + "/" + email.strip().toLowerCase(Locale.ROOT);
        if (accounts.get(key, ignored -> new AtomicInteger()).incrementAndGet() > limit)
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Try again in one minute");
    }
}
