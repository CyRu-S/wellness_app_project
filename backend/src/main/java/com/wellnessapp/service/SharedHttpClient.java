package com.wellnessapp.service;

import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.concurrent.*;

/** One lazy provider connection pool, instead of four permanent selector/worker pools. */
@Component
public class SharedHttpClient {
    private HttpClient client;
    private ThreadPoolExecutor executor;
    private boolean closed;

    public synchronized HttpClient get() {
        if (closed) throw new IllegalStateException("Provider transport is shutting down");
        if (client == null) {
            executor = new ThreadPoolExecutor(3, 3, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>(64), task -> {
                var thread = new Thread(task, "provider-http"); thread.setDaemon(true); return thread;
            });
            executor.allowCoreThreadTimeOut(true);
            client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
                    .executor(executor).followRedirects(HttpClient.Redirect.NEVER).build();
        }
        return client;
    }

    @PreDestroy public synchronized void close() {
        closed = true;
        if (client != null) client.shutdownNow();
        if (executor != null) executor.shutdownNow();
    }
}
