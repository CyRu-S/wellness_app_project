package com.wellnessapp;

import com.wellnessapp.entity.User;
import com.wellnessapp.repository.UserRepository;
import com.wellnessapp.security.JwtTokenProvider;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.cache.CacheManager;
import org.springframework.cache.caffeine.CaffeineCache;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.demo.seed-enabled=false", "spring.cache.type=caffeine", "spring.cache.cache-names=leaderboard,workspace",
        "spring.cache.caffeine.spec=maximumSize=4,expireAfterWrite=30s,recordStats",
        "spring.datasource.hikari.maximum-pool-size=5",
        "spring.datasource.url=jdbc:h2:mem:read-cache-load;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE"})
class ConcurrentReadCacheIntegrationTests {
    @LocalServerPort int port;
    @Autowired UserRepository users;
    @Autowired JwtTokenProvider tokens;
    @Autowired CacheManager caches;

    @Test void thirtyFiveConcurrentMembersShareOneCalculationAndWritesInvalidateIt() throws Exception {
        var accounts = new ArrayList<User>();
        for (int i = 0; i < 35; i++) accounts.add(users.save(User.builder().fullName("Load member " + i)
                .email("load-" + i + "@example.test").passwordHash("unused").role(User.Role.USER)
                .status(User.Status.ACTIVE).emailVerifiedAt(java.time.Instant.now()).build()));
        users.flush();
        var cache = ((CaffeineCache) caches.getCache("leaderboard")).getNativeCache();
        cache.invalidateAll();
        long before = cache.stats().loadSuccessCount();
        try (var client = HttpClient.newHttpClient(); var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var gate = new CountDownLatch(1);
            var tasks = new ArrayList<Future<Integer>>();
            for (var account : accounts) tasks.add(executor.submit(() -> {
                gate.await();
                var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/leaderboard"))
                        .timeout(Duration.ofSeconds(20))
                        .header("Authorization", "Bearer " + tokens.generate(account.getEmail(), "ROLE_USER", 0L)).GET().build();
                return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
            }));
            gate.countDown();
            for (var result : tasks) assertThat(result.get(25, TimeUnit.SECONDS)).isEqualTo(200);
            assertThat(cache.stats().loadSuccessCount() - before).isEqualTo(1);
            var account = accounts.getFirst();
            var write = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/water"))
                    .header("Authorization", "Bearer " + tokens.generate(account.getEmail(), "ROLE_USER", 0L))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"amountMl\":1000}")).build();
            assertThat(client.send(write, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(201);
            assertThat(cache.estimatedSize()).isZero();
            var memberMetrics = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/admin/performance"))
                    .header("Authorization", "Bearer " + tokens.generate(account.getEmail(), "ROLE_USER", 0L)).GET().build();
            assertThat(client.send(memberMetrics, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(403);
            var admin = users.findByEmailIgnoreCase("admin@mr-care.app").orElseThrow();
            var adminMetrics = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/admin/performance"))
                    .header("Authorization", "Bearer " + tokens.generate(admin.getEmail(), "ROLE_ADMIN", 0L)).GET().build();
            var metrics = client.send(adminMetrics, HttpResponse.BodyHandlers.ofString());
            assertThat(metrics.statusCode()).isEqualTo(200);
            assertThat(metrics.body()).contains("heap", "databasePool", "caches").doesNotContain("password", "example.test");
        }
    }
}
