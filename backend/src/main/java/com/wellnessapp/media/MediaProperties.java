package com.wellnessapp.media;

import jakarta.annotation.PostConstruct;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import java.net.URI;
import java.nio.file.Path;

@Data
@Configuration
@ConfigurationProperties(prefix = "app.media")
public class MediaProperties {
    private String storageBackend = "database";
    private Path directory = Path.of("./media");
    private boolean legacyReadsEnabled = true;
    private boolean legacyPurgeEnabled;
    private boolean cleanupEnabled = true;
    private int cleanupBatchSize = 100;
    private int pendingUploadTtlMinutes = 60;
    private int deletionLeaseSeconds = 120;
    private long maxImageBytes = 10_485_760;
    private long maxSourcePixels = 16_000_000;
    private int maxSourceDimension = 8192;
    private int maxDimension = 1600;
    private int thumbnailDimension = 384;
    private int processingConcurrency = 1;
    private int retentionDays = 7;
    private String s3Endpoint = "";
    private String s3Region = "";
    private String s3Bucket = "";
    private String s3AccessKeyId = "";
    private String s3SecretAccessKey = "";
    private boolean s3PathStyle;
    private int connectTimeoutMs = 3000;
    private int socketTimeoutMs = 10000;
    private int attemptTimeoutMs = 12000;
    private int apiTimeoutMs = 30000;
    private int maxAttempts = 2;

    @PostConstruct public void validate() {
        if (!java.util.Set.of("database", "filesystem", "s3").contains(storageBackend))
            throw new IllegalStateException("MEDIA_STORAGE_BACKEND must be database, filesystem, or s3");
        if (cleanupBatchSize < 1 || cleanupBatchSize > 100 || pendingUploadTtlMinutes < 5 || deletionLeaseSeconds < 60
                || maxImageBytes < 1 || maxImageBytes > 10_485_760 || maxSourcePixels < 1 || maxSourcePixels > 16_000_000
                || maxSourceDimension < 1 || maxSourceDimension > 8192 || maxDimension < 1 || maxDimension > 1600
                || thumbnailDimension < 1 || thumbnailDimension > maxDimension || processingConcurrency != 1
                || retentionDays < 1 || retentionDays > 365 || connectTimeoutMs < 1 || socketTimeoutMs < 1
                || attemptTimeoutMs < socketTimeoutMs || apiTimeoutMs < attemptTimeoutMs || maxAttempts < 1 || maxAttempts > 3)
            throw new IllegalStateException("Invalid bounded media processing settings");
        if (storageBackend.equals("s3")) {
            if (s3Endpoint.isBlank() || s3Region.isBlank() || s3Bucket.isBlank()
                    || s3AccessKeyId.isBlank() || s3SecretAccessKey.isBlank())
                throw new IllegalStateException("S3 endpoint, region, bucket and credentials are required");
            URI endpoint;
            try { endpoint = URI.create(s3Endpoint); }
            catch (IllegalArgumentException error) { throw new IllegalStateException("Invalid S3 endpoint"); }
            boolean local = java.util.Set.of("localhost", "127.0.0.1", "::1").contains(endpoint.getHost() == null ? "" : endpoint.getHost());
            if (endpoint.getHost() == null || endpoint.getUserInfo() != null || endpoint.getQuery() != null || endpoint.getFragment() != null
                    || !(endpoint.getRawPath().isEmpty() || endpoint.getRawPath().equals("/")
                        || (s3PathStyle && endpoint.getHost().endsWith(".storage.supabase.co")
                            && endpoint.getRawPath().equals("/storage/v1/s3")))
                    || !("https".equals(endpoint.getScheme()) || (local && "http".equals(endpoint.getScheme()))))
                throw new IllegalStateException("S3 endpoint must be an HTTPS origin or path-style Supabase Storage URL (HTTP allowed only on loopback)");
        }
    }
    // Never include credentials in diagnostics or generated toString output.
    @Override public String toString() { return "MediaProperties[backend=" + storageBackend + "]"; }
}
