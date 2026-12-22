package com.wellnessapp.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.mock.web.MockMultipartFile;
import java.nio.file.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

class MemoryOptimizationsTests {
    @TempDir Path temporary;

    @Test void providerTransportIsSharedAndCannotRestartAfterShutdown() throws Exception {
        var transport = new SharedHttpClient();
        assertThat(org.springframework.test.util.ReflectionTestUtils.getField(transport, "client")).isNull();
        var first = transport.get();
        assertThat(transport.get()).isSameAs(first);
        transport.close();
        assertThatThrownBy(transport::get).isInstanceOf(IllegalStateException.class);
        assertThat(first.awaitTermination(java.time.Duration.ofSeconds(2))).isTrue();
        assertThat(first.isTerminated()).isTrue();
    }

    @Test void largePhotosStreamCorrectlyAndReleaseTemporaryFilesAfterPartialAndFullReads() throws Exception {
        var source = new SingleConnectionDataSource("jdbc:h2:mem:large-media", "sa", "", true);
        try {
            var database = new JdbcTemplate(source);
            database.execute("create table media_objects (media_key varchar primary key, content bytea)");
            byte[] bytes = new byte[2 * 1024 * 1024];
            new Random(7).nextBytes(bytes); bytes[0] = (byte) 255; bytes[1] = (byte) 216; bytes[2] = (byte) 255;
            var storage = new MediaStorageService(database);
            database.execute("create table media_assets (id uuid, object_key varchar, backend varchar, state varchar, byte_size bigint)");
            var stored = new MediaStorageService.StoredMedia(UUID.randomUUID() + ".jpg", "large.jpg", "image/jpeg", bytes.length);
            database.update("insert into media_objects(media_key,content) values (?,?)",stored.key(),bytes);
            var before = temporaryFiles();
            var resource = storage.load(stored.key(), stored.size());
            assertThat(resource).isNotInstanceOf(org.springframework.core.io.ByteArrayResource.class);
            assertThat(resource.contentLength()).isEqualTo(bytes.length);
            try (var input = resource.getInputStream()) { assertThat(input.readNBytes(128)).containsExactly(Arrays.copyOf(bytes, 128)); }
            assertThat(temporaryFiles()).isEqualTo(before);
            try (var input = resource.getInputStream()) { assertThat(input.readAllBytes()).containsExactly(bytes); }
            assertThat(temporaryFiles()).isEqualTo(before);
            assertThatThrownBy(() -> storage.load(UUID.randomUUID() + ".jpg", bytes.length))
                    .isInstanceOf(com.wellnessapp.exception.NotFoundException.class);
        } finally { source.destroy(); }
    }

    @Test void linuxCountersReportResidentAndContainerMemoryAndTolerateOtherPlatforms() throws Exception {
        var status = temporary.resolve("status");
        Files.writeString(status, "Name: java\nVmRSS:\t12345 kB\n");
        assertThat(RuntimeMemoryMetrics.readResidentBytes(status).orElseThrow()).isEqualTo(12345L * 1024);
        var limit = temporary.resolve("memory.max");
        Files.writeString(limit, "536870912\n");
        assertThat(RuntimeMemoryMetrics.readLong(limit).orElseThrow()).isEqualTo(536870912);
        Files.writeString(limit, "max\n");
        assertThat(RuntimeMemoryMetrics.readLong(limit)).isEmpty();
        assertThat(RuntimeMemoryMetrics.readResidentBytes(temporary.resolve("absent"))).isEmpty();
    }

    private Set<Path> temporaryFiles() throws Exception {
        try (var files = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
            return files.filter(path -> path.getFileName().toString().startsWith("mr-care-media-")).collect(java.util.stream.Collectors.toSet());
        }
    }
}
