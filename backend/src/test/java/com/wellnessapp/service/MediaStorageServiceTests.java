package com.wellnessapp.service;

import com.wellnessapp.exception.BadRequestException;
import com.wellnessapp.exception.NotFoundException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MediaStorageServiceTests {
    @TempDir Path directory;

    @Test
    void rejectsSpoofedImagesAndTraversalKeys() {
        MediaStorageService storage = new MediaStorageService(org.mockito.Mockito.mock(org.springframework.jdbc.core.JdbcTemplate.class));

        MockMultipartFile fake = new MockMultipartFile("image", "fake.jpg", "image/jpeg", "not-an-image".getBytes());
        assertThatThrownBy(() -> storage.store(fake)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> storage.load("../secret.jpg")).isInstanceOf(NotFoundException.class);
    }

    private byte[] png(int width, int height) throws Exception {
        var image = new java.awt.image.BufferedImage(width,height,java.awt.image.BufferedImage.TYPE_INT_RGB);
        var out = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(image,"png",out); image.flush(); return out.toByteArray();
    }
    @Test void normalizesTwelveMegapixelPhotoAndThumbnailWithBoundedDimensions() throws Exception {
        var settings = new com.wellnessapp.media.MediaProperties();
        var normalizer = new com.wellnessapp.media.ImageNormalizer(settings);
        try (var result = normalizer.normalize(new MockMultipartFile("image","iphone.png","image/png",png(4000,3000)))) {
            var full = javax.imageio.ImageIO.read(result.full().toFile());
            var thumb = javax.imageio.ImageIO.read(result.thumbnail().toFile());
            org.assertj.core.api.Assertions.assertThat(full.getWidth()).isEqualTo(1600);
            org.assertj.core.api.Assertions.assertThat(full.getHeight()).isEqualTo(1200);
            org.assertj.core.api.Assertions.assertThat(thumb.getWidth()).isEqualTo(384);
            org.assertj.core.api.Assertions.assertThat(result.hash()).hasSize(64);
            org.assertj.core.api.Assertions.assertThat(result.size()).isEqualTo(java.nio.file.Files.size(result.full()));
        }
    }
    @Test void rejectsTruncatedMismatchedOversizedDimensionsAndUnderreportedBodies() throws Exception {
        var settings = new com.wellnessapp.media.MediaProperties();
        var normalizer = new com.wellnessapp.media.ImageNormalizer(settings);
        assertThatThrownBy(() -> normalizer.normalize(new MockMultipartFile("image","bad.png","image/png",new byte[]{(byte)137,80,78,71,13,10,26,10,1}))).isInstanceOf(BadRequestException.class);
        byte[] valid = png(10,10);
        assertThatThrownBy(() -> normalizer.normalize(new MockMultipartFile("image","wrong.jpg","image/jpeg",valid))).isInstanceOf(BadRequestException.class);
        settings.setMaxSourcePixels(50);
        assertThatThrownBy(() -> normalizer.normalize(new MockMultipartFile("image","big.png","image/png",valid))).isInstanceOf(BadRequestException.class);
        settings.setMaxImageBytes(16);
        var liar = new MockMultipartFile("image","large.png","image/png",valid) { @Override public long getSize() { return 1; } };
        assertThatThrownBy(() -> normalizer.normalize(liar)).isInstanceOf(BadRequestException.class);
    }
    @Test void decodesActualWebp() throws Exception {
        var normalizer = new com.wellnessapp.media.ImageNormalizer(new com.wellnessapp.media.MediaProperties());
        byte[] webp = java.util.Base64.getDecoder().decode("UklGRjwAAABXRUJQVlA4IDAAAADQAQCdASoDAAIAAUAmJaACdLoB+AADsAD+8ut//NgVzXPv9//S4P0uD9Lg/9KQAAA=");
        try (var result = normalizer.normalize(new MockMultipartFile("image","phone.webp","image/webp",webp))) {
            org.assertj.core.api.Assertions.assertThat(javax.imageio.ImageIO.read(result.full().toFile()).getWidth()).isEqualTo(3);
        }
    }
    @Test void filesystemRoundtripRejectsTraversalAndDatabaseTransactions() throws Exception {
        var store = new com.wellnessapp.media.FilesystemMediaObjectStore(directory);
        String key = java.util.UUID.randomUUID()+".jpg";
        var source = directory.resolve("source");java.nio.file.Files.write(source,png(8,6));
        store.put(key,source,"image/jpeg", "hash");
        org.assertj.core.api.Assertions.assertThat(store.head(key)).isEqualTo(java.nio.file.Files.size(source));
        try (var input = store.read(key)) { org.assertj.core.api.Assertions.assertThat(input.readAllBytes()).isEqualTo(java.nio.file.Files.readAllBytes(source)); }
        assertThatThrownBy(() -> store.read("../escape.jpg")).isInstanceOf(NotFoundException.class);
        org.springframework.transaction.support.TransactionSynchronizationManager.setActualTransactionActive(true);
        try { assertThatThrownBy(() -> store.delete(key)).isInstanceOf(IllegalStateException.class); }
        finally { org.springframework.transaction.support.TransactionSynchronizationManager.setActualTransactionActive(false); }
        store.delete(key); store.delete(key);
        assertThatThrownBy(() -> store.read(key)).isInstanceOf(NotFoundException.class);
    }
    @Test void s3ConfigurationFailsClosedAndRedactsCredentials() {
        var settings = new com.wellnessapp.media.MediaProperties();
        settings.setStorageBackend("s3");settings.setS3SecretAccessKey("sensitive-value");
        assertThatThrownBy(settings::validate).isInstanceOf(IllegalStateException.class);
        org.assertj.core.api.Assertions.assertThat(settings.toString()).doesNotContain("sensitive-value");
        settings.setS3Endpoint("http://example.com");settings.setS3Region("auto");settings.setS3Bucket("media");settings.setS3AccessKeyId("test");
        assertThatThrownBy(settings::validate).isInstanceOf(IllegalStateException.class);
        settings.setS3Endpoint("https://fixture.storage.supabase.co/storage/v1/s3");
        settings.setS3PathStyle(true);
        settings.validate();
        settings.setS3Endpoint("https://fixture.storage.supabase.co/storage/v1/s3/other");
        assertThatThrownBy(settings::validate).isInstanceOf(IllegalStateException.class);
    }
    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="PHASE3_S3_TEST", matches="local")
    void s3RoundtripChecksHeadersAndSignedDownloadWithoutBearerCredentials() throws Exception {
        var p = new com.wellnessapp.media.MediaProperties(); p.setStorageBackend("s3");
        p.setS3Endpoint("http://127.0.0.1:55438");p.setS3Region("us-east-1");p.setS3Bucket("phase3-media");
        p.setS3AccessKeyId("local");p.setS3SecretAccessKey("local");p.setS3PathStyle(true);
        try (var store = new com.wellnessapp.media.S3MediaObjectStore(p)) {
            String key = java.util.UUID.randomUUID()+".jpg";
            var source = directory.resolve("photo.jpg");java.nio.file.Files.write(source,png(8,6));
            store.put(key, source,"image/jpeg",com.wellnessapp.media.ImageNormalizer.sha256(source));
            org.assertj.core.api.Assertions.assertThat(store.head(key)).isEqualTo(java.nio.file.Files.size(source));
            try (var input = store.read(key)) { org.assertj.core.api.Assertions.assertThat(input.readAllBytes()).isEqualTo(java.nio.file.Files.readAllBytes(source)); }
            var uri = store.presign(key, java.time.Duration.ofSeconds(60));
            var response = java.net.http.HttpClient.newHttpClient().send(java.net.http.HttpRequest.newBuilder(uri).GET().build(),java.net.http.HttpResponse.BodyHandlers.ofByteArray());
            org.assertj.core.api.Assertions.assertThat(response.statusCode()).isEqualTo(200);
            org.assertj.core.api.Assertions.assertThat(response.headers().firstValue("content-type")).contains("image/jpeg");
            org.assertj.core.api.Assertions.assertThat(response.headers().firstValue("x-amz-meta-sha256")).contains(com.wellnessapp.media.ImageNormalizer.sha256(source));
            org.assertj.core.api.Assertions.assertThat(response.body()).isEqualTo(java.nio.file.Files.readAllBytes(source));
            store.delete(key);store.delete(key);
            assertThatThrownBy(() -> store.read(key)).isInstanceOf(NotFoundException.class);
        }
    }
    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="PHASE3_PG_TEST", matches="local")
    void postgresMigrationPreservesV24FactsAndProtectsMediaFromOtherRoles() throws Exception {
        String url = "jdbc:postgresql://127.0.0.1:"+System.getenv().getOrDefault("PHASE3_PG_PORT","55437")+"/"+System.getenv().getOrDefault("PHASE3_PG_DATABASE","wellness");
        var flyway24 = org.flywaydb.core.Flyway.configure().dataSource(url,"phase3_owner","").target("24").load();
        flyway24.migrate();
        var source = new org.springframework.jdbc.datasource.DriverManagerDataSource(url,"phase3_owner","");
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(source);
        jdbc.update("INSERT INTO users(id,full_name,email,password_hash,role,status) VALUES (500,'Migration fixture','fixture@example.invalid','preserved-bcrypt','USER','ACTIVE')");
        jdbc.update("INSERT INTO media_objects(media_key,content) VALUES ('00000000-0000-0000-0000-000000000001.jpg',?)",new byte[]{1,2,3});
        var flyway = org.flywaydb.core.Flyway.configure().dataSource(source).load();
        flyway.migrate(); flyway.validate();
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject("SELECT password_hash FROM users WHERE id=500",String.class)).isEqualTo("preserved-bcrypt");
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject("SELECT octet_length(content) FROM media_objects",Integer.class)).isEqualTo(3);
        var p = new com.wellnessapp.media.MediaProperties();p.setStorageBackend("filesystem");p.setDirectory(directory);
        var storage = new MediaStorageService(jdbc,p,new com.wellnessapp.media.ImageNormalizer(p),java.time.Clock.systemUTC());
        var photo = storage.store(new MockMultipartFile("image","profile.png","image/png",png(10,10)));
        var tx = new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(source));
        tx.executeWithoutResult(status -> storage.attach(photo.key(),500L,"PROFILE",java.time.Instant.now()));
        try (var input=storage.load(photo.key()).getInputStream()) { org.assertj.core.api.Assertions.assertThat(javax.imageio.ImageIO.read(input)).isNotNull(); }
        tx.executeWithoutResult(status -> storage.deleteQuietly(photo.key()));
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject("SELECT count(*) FROM media_deletion_tasks",Integer.class)).isEqualTo(2);
        jdbc.update("DELETE FROM users WHERE id=500");
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject("SELECT count(*) FROM media_deletion_tasks",Integer.class)).isEqualTo(2);
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject("SELECT owner_user_id FROM media_assets",Long.class)).isNull();
        try(var outsider=java.sql.DriverManager.getConnection(url,"phase3_other","");var statement=outsider.createStatement()) {
            assertThatThrownBy(() -> statement.executeQuery("SELECT * FROM media_assets")).isInstanceOf(java.sql.SQLException.class);
        }
        var cleanup = new MediaCleanupService(jdbc,storage,p,java.time.Clock.systemUTC(),new org.springframework.jdbc.datasource.DataSourceTransactionManager(source));
        try(var executor=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var first=executor.submit(cleanup::runOnce);var second=executor.submit(cleanup::runOnce);
            org.assertj.core.api.Assertions.assertThat(first.get()+second.get()).isEqualTo(2);
        }
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject("SELECT state FROM media_assets",String.class)).isEqualTo("DELETED");
        jdbc.execute("GRANT SELECT ON media_assets,media_deletion_tasks TO phase3_other");
        try(var outsider=java.sql.DriverManager.getConnection(url,"phase3_other","");var statement=outsider.createStatement()) {
            try(var rows=statement.executeQuery("SELECT count(*) FROM media_deletion_tasks")) { rows.next();org.assertj.core.api.Assertions.assertThat(rows.getInt(1)).isZero(); }
        }
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject("SELECT rolsuper OR rolbypassrls FROM pg_roles WHERE rolname=current_user",Boolean.class)).isFalse();
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject("SELECT relrowsecurity AND NOT relforcerowsecurity FROM pg_class WHERE oid='media_assets'::regclass",Boolean.class)).isTrue();
        storage.close();
    }

    @Test void failedSecondObjectUploadLeavesDurableReconciliationEvidence() throws Exception {
        var source = new org.springframework.jdbc.datasource.DriverManagerDataSource("jdbc:h2:mem:upload-failure;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        org.flywaydb.core.Flyway.configure().dataSource(source).load().migrate();
        var jdbc=new org.springframework.jdbc.core.JdbcTemplate(source);
        var settings=new com.wellnessapp.media.MediaProperties();settings.setStorageBackend("filesystem");
        var store=org.mockito.Mockito.mock(com.wellnessapp.media.MediaObjectStore.class);
        org.mockito.Mockito.doNothing().doThrow(new IllegalStateException("provider unavailable")).when(store)
                .put(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString());
        var storage=new MediaStorageService(jdbc,settings,new com.wellnessapp.media.ImageNormalizer(settings),java.time.Clock.systemUTC(),store);
        assertThatThrownBy(() -> storage.store(new MockMultipartFile("image","photo.png","image/png",png(10,10)))).isInstanceOf(IllegalStateException.class);
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject("SELECT state FROM media_assets",String.class)).isEqualTo("FAILED");
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject("SELECT thumbnail_key IS NOT NULL FROM media_assets",Boolean.class)).isTrue();
        org.mockito.Mockito.verify(store,org.mockito.Mockito.times(2)).put(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString());
    }
    @Test void rollbackAfterUploadAndSharedLegacyReferencesAreRecoverable() throws Exception {
        var source=new org.springframework.jdbc.datasource.DriverManagerDataSource("jdbc:h2:mem:upload-rollback;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        org.flywaydb.core.Flyway.configure().dataSource(source).load().migrate();
        var jdbc=new org.springframework.jdbc.core.JdbcTemplate(source);
        jdbc.update("INSERT INTO users(id,full_name,email,password_hash,role,status) VALUES (100,'Fixture','fixture@example.invalid','hash','USER','ACTIVE')");
        var settings=new com.wellnessapp.media.MediaProperties();settings.setStorageBackend("filesystem");settings.setDirectory(directory);
        var storage=new MediaStorageService(jdbc,settings,new com.wellnessapp.media.ImageNormalizer(settings),java.time.Clock.systemUTC());
        var stored=storage.store(new MockMultipartFile("image","profile.png","image/png",png(8,6)));
        var tx=new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(source));
        assertThatThrownBy(() -> tx.execute(status -> {
            storage.attach(stored.key(),100L,"PROFILE",java.time.Instant.now());
            throw new IllegalStateException("business write failed");
        })).isInstanceOf(IllegalStateException.class);
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject("SELECT state FROM media_assets",String.class)).isEqualTo("PENDING");
        tx.executeWithoutResult(status -> storage.deleteQuietly(stored.key()));
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject("SELECT count(*) FROM media_deletion_tasks",Integer.class)).isEqualTo(2);
        String legacy=java.util.UUID.randomUUID()+".jpg";
        jdbc.update("INSERT INTO media_objects(media_key,content) VALUES (?,?)",legacy,new byte[]{1,2,3});
        jdbc.update("INSERT INTO user_profiles(user_id,photo_media_key) VALUES (100,?)",legacy);
        storage.deleteQuietly(legacy);
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject("SELECT octet_length(content) FROM media_objects WHERE media_key=?",Integer.class,legacy)).isEqualTo(3);
        jdbc.update("UPDATE user_profiles SET photo_media_key=NULL WHERE user_id=100");storage.deleteQuietly(legacy);
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject("SELECT count(*) FROM media_objects",Integer.class)).isZero();
        storage.close();
    }

    @Test void rotatesJpegExifBeforeRemovingMetadataAndRejectsTruncatedEndMarker() throws Exception {
        var source=new java.awt.image.BufferedImage(10,6,java.awt.image.BufferedImage.TYPE_INT_RGB);
        var original=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(source,"jpeg",original);source.flush();
        byte[] jpeg=original.toByteArray();
        var app1=new java.io.ByteArrayOutputStream();
        var data=new java.io.DataOutputStream(app1);
        data.writeShort(0xffe1);data.writeShort(34);data.write(new byte[]{69,120,105,102,0,0});
        data.write(new byte[]{73,73,42,0,8,0,0,0,1,0,18,1,3,0,1,0,0,0,6,0,0,0,0,0,0,0});
        var tagged=new java.io.ByteArrayOutputStream();tagged.write(jpeg,0,2);tagged.write(app1.toByteArray());tagged.write(jpeg,2,jpeg.length-2);
        var normalizer=new com.wellnessapp.media.ImageNormalizer(new com.wellnessapp.media.MediaProperties());
        try(var result=normalizer.normalize(new MockMultipartFile("image","phone.jpg","image/jpeg",tagged.toByteArray()))) {
            var decoded=javax.imageio.ImageIO.read(result.full().toFile());
            org.assertj.core.api.Assertions.assertThat(decoded.getWidth()).isEqualTo(6);
            org.assertj.core.api.Assertions.assertThat(decoded.getHeight()).isEqualTo(10);
            org.assertj.core.api.Assertions.assertThat(new String(java.nio.file.Files.readAllBytes(result.full()),java.nio.charset.StandardCharsets.ISO_8859_1)).doesNotContain("Exif");
        }
        byte[] truncated=java.util.Arrays.copyOf(jpeg,jpeg.length-2);
        assertThatThrownBy(() -> normalizer.normalize(new MockMultipartFile("image","broken.jpg","image/jpeg",truncated))).isInstanceOf(BadRequestException.class);
    }

    @Test void expiryAlwaysUsesOriginalPostingTimestamp() {
        var settings=new com.wellnessapp.media.MediaProperties();
        var posted=java.time.Instant.parse("2026-12-01T23:59:45Z");
        var post=com.wellnessapp.entity.MealPost.builder().id(1L).postedAt(posted).mediaKey(java.util.UUID.randomUUID()+".jpg").build();
        var exact=posted.plus(java.time.Duration.ofDays(7));
        var before=new com.wellnessapp.media.MealImagePolicy(settings,java.time.Clock.fixed(exact.minusNanos(1),java.time.ZoneOffset.UTC));
        org.assertj.core.api.Assertions.assertThat(before.available(post)).isTrue();
        var at=new com.wellnessapp.media.MealImagePolicy(settings,java.time.Clock.fixed(exact,java.time.ZoneOffset.UTC));
        org.assertj.core.api.Assertions.assertThat(at.available(post)).isFalse();
        org.assertj.core.api.Assertions.assertThat(at.imageUrl(post)).isNull();
        org.assertj.core.api.Assertions.assertThat(at.expiresAt(post)).isEqualTo(exact);
        settings.setRetentionDays(10);
        org.assertj.core.api.Assertions.assertThat(at.expiresAt(post)).isEqualTo(posted.plus(java.time.Duration.ofDays(10)));
    }
    @Test void deletionWorkerRetriesOutsideTransactionsAndRecoversAnExpiredLease() throws Exception {
        var source=new org.springframework.jdbc.datasource.DriverManagerDataSource("jdbc:h2:mem:deletion-retries;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        org.flywaydb.core.Flyway.configure().dataSource(source).load().migrate();
        var jdbc=new org.springframework.jdbc.core.JdbcTemplate(source);
        var settings=new com.wellnessapp.media.MediaProperties();settings.setStorageBackend("filesystem");
        var now=new java.util.concurrent.atomic.AtomicReference<>(java.time.Instant.parse("2026-12-18T10:00:00Z"));
        var clock=org.mockito.Mockito.mock(java.time.Clock.class);org.mockito.Mockito.when(clock.instant()).thenAnswer(call -> now.get());
        var objects=org.mockito.Mockito.mock(com.wellnessapp.media.MediaObjectStore.class);
        var storage=new MediaStorageService(jdbc,settings,new com.wellnessapp.media.ImageNormalizer(settings),clock,objects);
        var stored=storage.store(new MockMultipartFile("image","meal.png","image/png",png(8,6)));
        var manager=new org.springframework.jdbc.datasource.DataSourceTransactionManager(source);
        new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(status -> storage.queueDeletion(stored.key(),"ABANDONED"));
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        org.mockito.Mockito.doAnswer(call -> {
            org.assertj.core.api.Assertions.assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            if(calls.getAndIncrement()==0) throw new IllegalStateException("provider unavailable");return null;
        }).when(objects).delete(org.mockito.ArgumentMatchers.anyString());
        var worker=new MediaCleanupService(jdbc,storage,settings,clock,manager);
        org.assertj.core.api.Assertions.assertThat(worker.runOnce()).isEqualTo(1);
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject("SELECT count(*) FROM media_deletion_tasks WHERE status='PENDING'",Integer.class)).isEqualTo(1);
        var stale=java.util.UUID.randomUUID();
        jdbc.update("UPDATE media_deletion_tasks SET status='CLAIMED',claim_token=?,lease_until=? WHERE status='PENDING'",stale,java.sql.Timestamp.from(now.get().minusSeconds(1)));
        org.assertj.core.api.Assertions.assertThat(worker.runOnce()).isEqualTo(1);
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject("SELECT state FROM media_assets",String.class)).isEqualTo("DELETED");
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject("SELECT count(*) FROM media_deletion_tasks WHERE status='DONE'",Integer.class)).isEqualTo(2);
        org.assertj.core.api.Assertions.assertThat(jdbc.update("UPDATE media_deletion_tasks SET status='PENDING' WHERE claim_token=?",stale)).isZero();
    }
    @Test void abandonedUploadsAreReconciledButReferencesAndLegacyPurgeGateArePreserved() throws Exception {
        var source=new org.springframework.jdbc.datasource.DriverManagerDataSource("jdbc:h2:mem:abandoned-uploads;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        org.flywaydb.core.Flyway.configure().dataSource(source).load().migrate();
        var jdbc=new org.springframework.jdbc.core.JdbcTemplate(source);
        var settings=new com.wellnessapp.media.MediaProperties();
        var old=java.time.Instant.now().minusSeconds(7200);
        var storage=new MediaStorageService(jdbc,settings,new com.wellnessapp.media.ImageNormalizer(settings),java.time.Clock.fixed(old,java.time.ZoneOffset.UTC));
        var stored=storage.store(new MockMultipartFile("image","abandoned.png","image/png",png(8,6)));
        var worker=new MediaCleanupService(jdbc,storage,settings,java.time.Clock.systemUTC(),new org.springframework.jdbc.datasource.DataSourceTransactionManager(source));
        org.assertj.core.api.Assertions.assertThat(worker.runOnce()).isEqualTo(2);
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject("SELECT count(*) FROM media_objects",Integer.class)).isZero();
        String key=java.util.UUID.randomUUID()+".jpg";jdbc.update("INSERT INTO media_objects(media_key,content) VALUES (?,?)",key,new byte[]{1});
        storage.load(key,1);
        storage.load(key,1);
        org.assertj.core.api.Assertions.assertThat(storage.photoCacheStats()).containsEntry("hits",1L);
        storage.queueExpired(key);
        org.assertj.core.api.Assertions.assertThat(worker.runOnce()).isEqualTo(1);
        jdbc.update("INSERT INTO media_objects(media_key,content) VALUES (?,?)",key,new byte[]{2});
        org.assertj.core.api.Assertions.assertThat(storage.load(key,1).getInputStream().read()).isEqualTo(2);
        storage.queueDeletion(key,"MIGRATION_LEGACY");
        org.assertj.core.api.Assertions.assertThat(worker.runOnce()).isZero();
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject("SELECT count(*) FROM media_objects",Integer.class)).isEqualTo(1);
        settings.setLegacyPurgeEnabled(true);
        org.assertj.core.api.Assertions.assertThat(worker.runOnce()).isEqualTo(1);
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject("SELECT count(*) FROM media_objects",Integer.class)).isZero();
    }



    @Test void pausedUploadCannotResurrectDeletedPendingMediaAndLateWritesAreDeletedAgain() throws Exception {
        var source=new org.springframework.jdbc.datasource.DriverManagerDataSource("jdbc:h2:mem:paused-upload;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        org.flywaydb.core.Flyway.configure().dataSource(source).load().migrate();
        var jdbc=new org.springframework.jdbc.core.JdbcTemplate(source);
        var settings=new com.wellnessapp.media.MediaProperties();settings.setStorageBackend("filesystem");
        var now=new java.util.concurrent.atomic.AtomicReference<>(java.time.Instant.parse("2026-12-18T10:00:00Z"));
        var clock=org.mockito.Mockito.mock(java.time.Clock.class);org.mockito.Mockito.when(clock.instant()).thenAnswer(call -> now.get());
        var objects=org.mockito.Mockito.mock(com.wellnessapp.media.MediaObjectStore.class);
        var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
        var content=new java.util.concurrent.ConcurrentHashMap<String,byte[]>();
        var first=new java.util.concurrent.atomic.AtomicBoolean(true);
        org.mockito.Mockito.doAnswer(call -> {
            if(first.getAndSet(false)) { entered.countDown(); if(!release.await(10,java.util.concurrent.TimeUnit.SECONDS)) throw new IllegalStateException("test upload timed out"); }
            content.put(call.getArgument(0),java.nio.file.Files.readAllBytes(call.getArgument(1)));return null;
        }).when(objects).put(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString());
        org.mockito.Mockito.doAnswer(call -> { content.remove(call.getArgument(0));return null; }).when(objects).delete(org.mockito.ArgumentMatchers.anyString());
        var storage=new MediaStorageService(jdbc,settings,new com.wellnessapp.media.ImageNormalizer(settings),clock,objects);
        var worker=new MediaCleanupService(jdbc,storage,settings,clock,new org.springframework.jdbc.datasource.DataSourceTransactionManager(source));
        try(var executor=java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var bytes=png(8,6);
            var upload=executor.submit(() -> storage.store(new MockMultipartFile("image","paused.png","image/png",bytes)));
            org.assertj.core.api.Assertions.assertThat(entered.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            now.set(now.get().plusSeconds(7200));
            org.assertj.core.api.Assertions.assertThat(worker.runOnce()).isEqualTo(2);
            release.countDown();
            assertThatThrownBy(upload::get).isInstanceOf(java.util.concurrent.ExecutionException.class).hasCauseInstanceOf(IllegalStateException.class);
            org.assertj.core.api.Assertions.assertThat(content).hasSize(2);
            org.assertj.core.api.Assertions.assertThat(worker.runOnce()).isEqualTo(2);
            org.assertj.core.api.Assertions.assertThat(content).isEmpty();
            org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject("SELECT state FROM media_assets",String.class)).isEqualTo("DELETED");
        } finally { release.countDown(); }
    }
}
