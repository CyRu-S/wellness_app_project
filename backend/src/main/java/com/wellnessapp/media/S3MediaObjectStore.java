package com.wellnessapp.media;

import software.amazon.awssdk.auth.credentials.*;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.*;
import software.amazon.awssdk.services.s3.model.*;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import java.net.URI;
import java.time.Duration;
import java.nio.file.Path;
import java.io.InputStream;

public final class S3MediaObjectStore implements MediaObjectStore {
    private final S3Client client;
    private final S3Presigner presigner;
    private final String bucket;
    public S3MediaObjectStore(MediaProperties p) {
        p.validate();
        bucket = p.getS3Bucket();
        var credentials = StaticCredentialsProvider.create(AwsBasicCredentials.create(p.getS3AccessKeyId(), p.getS3SecretAccessKey()));
        var config = S3Configuration.builder().pathStyleAccessEnabled(p.isS3PathStyle()).build();
        var endpoint = URI.create(p.getS3Endpoint());
        client = S3Client.builder().endpointOverride(endpoint).region(Region.of(p.getS3Region())).credentialsProvider(credentials)
                .serviceConfiguration(config)
                .httpClientBuilder(UrlConnectionHttpClient.builder().connectionTimeout(Duration.ofMillis(p.getConnectTimeoutMs()))
                        .socketTimeout(Duration.ofMillis(p.getSocketTimeoutMs())))
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
                .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofMillis(p.getApiTimeoutMs()))
                        .apiCallAttemptTimeout(Duration.ofMillis(p.getAttemptTimeoutMs()))
                        .retryStrategy(r -> r.maxAttempts(p.getMaxAttempts())))
                .build();
        presigner = S3Presigner.builder().endpointOverride(endpoint).region(Region.of(p.getS3Region()))
                .credentialsProvider(credentials).serviceConfiguration(config).build();
    }
    @Override public void put(String key, Path file, String type, String sha256) {
        MediaObjectStore.outsideTransaction(); MediaObjectStore.validateKey(key);
        client.putObject(PutObjectRequest.builder().bucket(bucket).key(key).contentType(type)
                .metadata(java.util.Map.of("sha256", sha256)).build(), RequestBody.fromFile(file));
    }
    @Override public InputStream read(String key) {
        MediaObjectStore.outsideTransaction(); MediaObjectStore.validateKey(key);
        try { return client.getObject(GetObjectRequest.builder().bucket(bucket).key(key).build()); }
        catch (NoSuchKeyException error) { throw new com.wellnessapp.exception.NotFoundException("Photo not found"); }
    }
    @Override public long head(String key) {
        MediaObjectStore.outsideTransaction(); MediaObjectStore.validateKey(key);
        return client.headObject(HeadObjectRequest.builder().bucket(bucket).key(key).build()).contentLength();
    }
    @Override public void delete(String key) {
        MediaObjectStore.outsideTransaction(); MediaObjectStore.validateKey(key);
        client.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).build());
    }
    @Override public URI presign(String key, Duration ttl) {
        MediaObjectStore.outsideTransaction(); MediaObjectStore.validateKey(key);
        if (ttl.isNegative() || ttl.isZero() || ttl.compareTo(Duration.ofSeconds(60)) > 0) throw new IllegalArgumentException("Invalid download TTL");
        return URI.create(presigner.presignGetObject(r -> r.signatureDuration(ttl)
                .getObjectRequest(g -> g.bucket(bucket).key(key))).url().toString());
    }
    @Override public void close() { presigner.close(); client.close(); }
}
