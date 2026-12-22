package com.wellnessapp.media;

import java.io.InputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.net.URI;

public interface MediaObjectStore extends AutoCloseable {
    void put(String key, Path file, String contentType, String sha256);
    InputStream read(String key);
    long head(String key);
    void delete(String key);
    default URI presign(String key, Duration ttl) { throw new UnsupportedOperationException("Signed downloads are unavailable"); }
    @Override default void close() {}
    static void validateKey(String key) {
        if (key == null || !key.matches("[a-fA-F0-9-]{36}(-thumb)?\\.(jpg|png|webp)"))
            throw new com.wellnessapp.exception.NotFoundException("Photo not found");
    }
    static void outsideTransaction() {
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Object storage must run outside a database transaction");
    }
}
