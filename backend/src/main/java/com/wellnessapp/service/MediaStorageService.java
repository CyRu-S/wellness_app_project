package com.wellnessapp.service;

import com.wellnessapp.exception.BadRequestException;
import com.wellnessapp.media.*;
import java.sql.Timestamp;
import java.time.Instant;
import org.springframework.transaction.annotation.*;
import org.springframework.beans.factory.annotation.Autowired;
import com.wellnessapp.exception.NotFoundException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.AbstractResource;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.Locale;
import java.util.UUID;

@Service
public class MediaStorageService {

    // Immutable object keys only. Caller authorization and expiry checks precede every read.
    private final com.github.benmanes.caffeine.cache.Cache<String, byte[]> photos =
            com.github.benmanes.caffeine.cache.Caffeine.newBuilder()
                    .maximumWeight(8L * 1024 * 1024)
                    .weigher((String key, byte[] value) -> value.length + 256)
                    .expireAfterWrite(java.time.Duration.ofMinutes(5))
                    .recordStats().build();
    public java.util.Map<String, Long> photoCacheStats() {
        var stats = photos.stats();
        return java.util.Map.of("hits", stats.hitCount(), "misses", stats.missCount(), "evictions", stats.evictionCount());
    }
    private final JdbcTemplate database;
    private final MediaProperties settings;
    private final ImageNormalizer normalizer;
    private final MediaObjectStore external;
    private final java.time.Clock clock;
    private final org.springframework.transaction.support.TransactionTemplate cleanupTransaction;
    @Autowired
    public MediaStorageService(JdbcTemplate database, MediaProperties settings, ImageNormalizer normalizer, java.time.Clock clock) {
        this(database, settings, normalizer, clock, switch(settings.getStorageBackend()) {
            case "s3" -> new S3MediaObjectStore(settings);
            case "filesystem" -> new FilesystemMediaObjectStore(settings.getDirectory());
            default -> null;
        });
    }
    MediaStorageService(JdbcTemplate database, MediaProperties settings, ImageNormalizer normalizer,
                        java.time.Clock clock, MediaObjectStore external) {
        this.database = database; this.settings = settings; this.normalizer = normalizer;
        this.clock = clock; this.external = external;
        this.cleanupTransaction = database.getDataSource()==null ? null : new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(database.getDataSource()));
    }
    public MediaStorageService(JdbcTemplate database) {
        this(database, new MediaProperties(), new ImageNormalizer(new MediaProperties()), java.time.Clock.systemUTC());
    }
    @jakarta.annotation.PreDestroy public void close() { if (external != null) external.close(); }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public StoredMedia store(MultipartFile image) {
        MediaObjectStore.outsideTransaction();
        try (var normalized = normalizer.normalize(image)) {
            UUID id = UUID.randomUUID();
            String key = id + ".jpg", thumbnail = id + "-thumb.jpg";
            String backend = external == null ? "LEGACY_DB" : settings.getStorageBackend().toUpperCase(Locale.ROOT);
            Instant now = clock.instant();
            database.update("INSERT INTO media_assets (id,backend,state,object_key,thumbnail_key,content_type,byte_size,sha256,thumbnail_size,thumbnail_sha256,original_created_at,created_at,updated_at) VALUES (?,?,'PENDING',?,?,'image/jpeg',?,?,?,?,?,?,?)",
                    id, backend, key, thumbnail, normalized.size(), normalized.hash(), normalized.thumbnailSize(), normalized.thumbnailHash(),
                    Timestamp.from(now), Timestamp.from(now), Timestamp.from(now));
            try {
                if (external == null) { putDatabase(key, normalized.full()); putDatabase(thumbnail, normalized.thumbnail()); }
                else {
                    external.put(key, normalized.full(), "image/jpeg", normalized.hash());
                    external.put(thumbnail, normalized.thumbnail(), "image/jpeg", normalized.thumbnailHash());
                }
                String state=database.queryForObject("SELECT state FROM media_assets WHERE id=?",String.class,id);
                if (!"PENDING".equals(state)) {
                    queueDeletion(key,"ABANDONED");
                    throw new IllegalStateException("Photo upload expired before finalization");
                }
                return new StoredMedia(key, safeOriginalName(image.getOriginalFilename()), "image/jpeg", normalized.size());
            } catch (RuntimeException error) {
                database.update("UPDATE media_assets SET state='FAILED',updated_at=? WHERE id=? AND state='PENDING'", Timestamp.from(clock.instant()), id);
                throw new IllegalStateException("Unable to store photo", error);
            }
        }
    }
    private void putDatabase(String key, java.nio.file.Path file) {
        try (var input = Files.newInputStream(file)) {
            long size = Files.size(file);
            database.update(connection -> {
                var statement = connection.prepareStatement("INSERT INTO media_objects(media_key,content) VALUES (?,?)");
                statement.setString(1,key); statement.setBinaryStream(2,input,size); return statement;
            });
        } catch (IOException error) { throw new IllegalStateException("Unable to store photo", error); }
    }
    /** Attach only within the business transaction, after rechecking account access. */
    public UUID attach(String key, Long ownerId, String purpose, Instant createdAt) {
        if (!java.util.Set.of("MEAL", "PROFILE").contains(purpose)) throw new IllegalArgumentException("Invalid media purpose");
        Instant expiry = purpose.equals("MEAL") ? createdAt.plus(java.time.Duration.ofDays(settings.getRetentionDays())) : null;
        int count = database.update("UPDATE media_assets SET owner_user_id=?,purpose=?,state='READY',original_created_at=?,expires_at=?,updated_at=?,version=version+1 WHERE object_key=? AND state='PENDING'",
                ownerId, purpose, Timestamp.from(createdAt), expiry == null ? null : Timestamp.from(expiry), Timestamp.from(clock.instant()), key);
        if (count != 1) throw new IllegalStateException("Photo upload is no longer available");
        return UUID.fromString(key.substring(0,36));
    }

    // A permission probe must never download the object or read its BYTEA payload.
    public void checkReadable(String key) {
        validateKey(key);
        if (externalResource(key) != null) return;
        if (!settings.isLegacyReadsEnabled() || database.query(
                "SELECT 1 FROM media_objects WHERE media_key = ?", (rs, row) -> rs.getInt(1), key).isEmpty())
            throw new NotFoundException("Photo not found");
    }

    public Resource load(String key) {
        validateKey(key);
        Resource object = externalResource(key);
        if (object != null) return object;
        if (!settings.isLegacyReadsEnabled()) throw new NotFoundException("Photo not found");
        var lengths = database.query("SELECT octet_length(content) FROM media_objects WHERE media_key = ?", (rs, row) -> rs.getLong(1), key);
        if (lengths.isEmpty()) throw new NotFoundException("Photo not found");
        if (lengths.getFirst() == 0) return new ByteArrayResource(new byte[0]);
        return load(key, lengths.getFirst());
    }

    public Resource load(String key, long size) {
        validateKey(key);
        Resource object = externalResource(key);
        if (object != null) return object;
        if (!settings.isLegacyReadsEnabled()) throw new NotFoundException("Photo not found");
        if (size <= 0) return load(key);
        if (size > 256 * 1024) {
            if (database.query("SELECT 1 FROM media_objects WHERE media_key = ?", (rs, row) -> rs.getInt(1), key).isEmpty())
                throw new NotFoundException("Photo not found");
            return new AbstractResource() {
                @Override public String getDescription() { return "Private media"; }
                @Override public String getFilename() { return key; }
                @Override public long contentLength() { return size; }
                @Override public InputStream getInputStream() throws IOException { return temporaryDownload(key); }
            };
        }
        byte[] bytes = photos.get(key, id -> {
            var rows = database.query("SELECT content FROM media_objects WHERE media_key = ?", (rs, row) -> rs.getBytes(1), id);
            if (rows.isEmpty()) throw new NotFoundException("Photo not found");
            return rows.getFirst();
        });
        return new ByteArrayResource(bytes);
    }

    private InputStream temporaryDownload(String key) throws IOException {
        // The database connection and driver buffer are released before a slow
        // phone receives the file. The temporary file is removed on stream close,
        // including aborted responses and range requests. Small photos stay fast.
        var file = Files.createTempFile("mr-care-media-", ".tmp");
        try {
            database.query("SELECT content FROM media_objects WHERE media_key = ?", rs -> {
                if (!rs.next()) throw new NotFoundException("Photo not found");
                try (var input = rs.getBinaryStream(1); var output = Files.newOutputStream(file)) {
                    input.transferTo(output);
                } catch (IOException error) { throw new UncheckedIOException(error); }
                return null;
            }, key);
            return Files.newInputStream(file, StandardOpenOption.READ, StandardOpenOption.DELETE_ON_CLOSE);
        } catch (RuntimeException | IOException error) {
            Files.deleteIfExists(file);
            throw error;
        }
    }

    private Resource externalResource(String key) {
        var assets = database.query("SELECT backend,state,byte_size FROM media_assets WHERE object_key=?", (rs,row) ->
                new Object[]{rs.getString(1),rs.getString(2),rs.getLong(3)},key);
        if (assets.isEmpty() || assets.getFirst()[0].equals("LEGACY_DB")) return null;
        var asset = assets.getFirst();
        if (!asset[1].equals("READY") || external == null || !asset[0].equals(settings.getStorageBackend().toUpperCase(Locale.ROOT)))
            throw new NotFoundException("Photo not found");
        return new AbstractResource() {
            @Override public String getDescription() { return "Private media"; }
            @Override public String getFilename() { return key; }
            @Override public long contentLength() { return (Long)asset[2]; }
            @Override public InputStream getInputStream() throws IOException {
                long size = contentLength();
                if (size <= 0 || size > 256 * 1024) return external.read(key);
                try {
                    return new java.io.ByteArrayInputStream(photos.get(key, id -> {
                        try (var input = external.read(id)) {
                            var data = input.readNBytes((int) size + 1);
                            if (data.length != size) throw new IOException("Invalid media length");
                            return data;
                        } catch (IOException e) { throw new UncheckedIOException(e); }
                    }));
                } catch (UncheckedIOException e) { throw e.getCause(); }
            }
        };
    }
    // External deletion is durable and runs after the transaction that detaches the reference.
    public void deleteQuietly(String key) { queueDeletion(key,"DETACHED"); }
    public void queueExpired(String key) { queueDeletion(key,"EXPIRED"); }

    public void queueDeletion(String key, String reason) {
        if(cleanupTransaction!=null && !org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) {
            cleanupTransaction.executeWithoutResult(status -> queueDeletionInTransaction(key,reason));
        } else queueDeletionInTransaction(key,reason);
    }
    private void queueDeletionInTransaction(String key,String reason) {
        if (key==null || hasReferences(key)) return;
        photos.invalidate(key);
        var assets=database.query("SELECT id,backend,thumbnail_key FROM media_assets WHERE object_key=?",(rs,row) ->
                new Object[]{rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3)},key);
        if (assets.isEmpty()) {
            // Explicit user deletes retain their previous transactional database behavior.
            if (reason.equals("DETACHED")) database.update("DELETE FROM media_objects WHERE media_key=?",key);
            else enqueue(null,"LEGACY_DB",key,reason);
            return;
        }
        var asset=assets.getFirst();
        if (asset[1].equals("LEGACY_DB") && reason.equals("DETACHED")) {
            database.update("DELETE FROM media_objects WHERE media_key=? OR media_key=?",key,asset[2]);
            database.update("UPDATE media_assets SET state='DELETED',updated_at=? WHERE id=?",Timestamp.from(clock.instant()),asset[0]);
            return;
        }
        // Serialize enqueue/state changes for this immutable asset with claims and finalization.
        database.queryForObject("SELECT id FROM media_assets WHERE id=? FOR UPDATE",UUID.class,asset[0]);
        enqueue((UUID)asset[0],(String)asset[1],key,reason);
        if (asset[2]!=null) enqueue((UUID)asset[0],(String)asset[1],(String)asset[2],reason);
        database.update("UPDATE media_assets SET state='DELETING',updated_at=? WHERE id=?",Timestamp.from(clock.instant()),asset[0]);
    }
    private void enqueue(UUID id,String backend,String key,String reason) {
        var now=Timestamp.from(clock.instant());
        // Reopen completed cleanup if a paused upload finishes after an earlier deletion.
        int updated=database.update("UPDATE media_deletion_tasks SET reason=?,status='PENDING',claim_token=NULL,lease_until=NULL,next_attempt_at=?,completed_at=NULL WHERE backend=? AND object_key=?",reason,now,backend,key);
        if(updated==0) database.update("INSERT INTO media_deletion_tasks(id,asset_id,backend,object_key,reason,status,next_attempt_at,created_at) VALUES (?,?,?,?,?,'PENDING',?,?)",UUID.randomUUID(),id,backend,key,reason,now,now);
    }
    public boolean hasReferences(String key) {
        Long count=database.queryForObject("SELECT (SELECT count(*) FROM meal_posts WHERE media_key=? OR (media_key IS NOT NULL AND legacy_media_key=?)) + (SELECT count(*) FROM user_profiles WHERE photo_media_key=? OR legacy_photo_media_key=?)",Long.class,key,key,key,key);
        return count!=null && count>0;
    }
    public void deleteObject(String backend,String key) {
        photos.invalidate(key);
        MediaObjectStore.outsideTransaction();
        if (hasReferences(key)) throw new IllegalStateException("Photo is still referenced");
        if (backend.equals("LEGACY_DB")) {
            database.update("DELETE FROM media_objects WHERE media_key=? AND NOT EXISTS (SELECT 1 FROM meal_posts WHERE media_key=?) AND NOT EXISTS (SELECT 1 FROM user_profiles WHERE photo_media_key=?)",key,key,key);
        } else {
            if(external==null || !backend.equals(settings.getStorageBackend().toUpperCase(Locale.ROOT)))
                throw new IllegalStateException("Storage backend is unavailable for cleanup");
            external.delete(key);
        }
    }

    private void validateKey(String key) {
        if (key == null || !key.matches("[a-fA-F0-9-]{36}\\.(jpg|png|webp)")) {
            throw new NotFoundException("Meal photo not found");
        }
    }

    static boolean matchesSignature(byte[] bytes, String contentType) {
        return switch (contentType) {
            case "image/jpeg" -> bytes.length >= 3 && unsigned(bytes[0]) == 0xFF && unsigned(bytes[1]) == 0xD8 && unsigned(bytes[2]) == 0xFF;
            case "image/png" -> bytes.length >= 8 && unsigned(bytes[0]) == 0x89 && bytes[1] == 0x50 && bytes[2] == 0x4E && bytes[3] == 0x47
                    && bytes[4] == 0x0D && bytes[5] == 0x0A && bytes[6] == 0x1A && bytes[7] == 0x0A;
            case "image/webp" -> bytes.length >= 12 && ascii(bytes, 0, "RIFF") && ascii(bytes, 8, "WEBP");
            default -> false;
        };
    }

    private static boolean ascii(byte[] bytes, int offset, String expected) {
        if (bytes.length < offset + expected.length()) return false;
        for (int i = 0; i < expected.length(); i++) if (bytes[offset + i] != (byte) expected.charAt(i)) return false;
        return true;
    }

    private static int unsigned(byte value) { return value & 0xFF; }

    private String safeOriginalName(String originalName) {
        if (originalName == null || originalName.isBlank()) return "meal-photo";
        String normalised = originalName.replace('\\', '/');
        String name = normalised.substring(normalised.lastIndexOf('/') + 1).replace("\r", "").replace("\n", "");
        return name.substring(0, Math.min(name.length(), 255));
    }

    public record StoredMedia(String key, String originalName, String contentType, long size) {}
}
