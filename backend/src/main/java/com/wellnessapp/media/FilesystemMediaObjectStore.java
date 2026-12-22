package com.wellnessapp.media;

import java.io.*;
import java.nio.file.*;

public final class FilesystemMediaObjectStore implements MediaObjectStore {
    private final Path root;
    public FilesystemMediaObjectStore(Path directory) {
        try { Files.createDirectories(directory); root = directory.toRealPath(); }
        catch (IOException error) { throw new IllegalStateException("Unable to open media directory", error); }
    }
    private Path path(String key) {
        MediaObjectStore.validateKey(key);
        Path file = root.resolve(key).normalize();
        if (!file.getParent().equals(root) || Files.isSymbolicLink(file)) throw new IllegalArgumentException("Invalid media path");
        return file;
    }
    @Override public void put(String key, Path source, String type, String hash) {
        MediaObjectStore.outsideTransaction();
        try (var in = Files.newInputStream(source); var out = Files.newOutputStream(path(key), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            in.transferTo(out);
        } catch (IOException error) { throw new IllegalStateException("Unable to store photo", error); }
    }
    @Override public InputStream read(String key) {
        MediaObjectStore.outsideTransaction();
        try { return Files.newInputStream(path(key), LinkOption.NOFOLLOW_LINKS); }
        catch (NoSuchFileException error) { throw new com.wellnessapp.exception.NotFoundException("Photo not found"); }
        catch (IOException error) { throw new IllegalStateException("Unable to read photo", error); }
    }
    @Override public long head(String key) {
        MediaObjectStore.outsideTransaction();
        try { return Files.size(path(key)); } catch (IOException error) { throw new IllegalStateException("Unable to inspect photo", error); }
    }
    @Override public void delete(String key) {
        MediaObjectStore.outsideTransaction();
        try { Files.deleteIfExists(path(key)); } catch (IOException error) { throw new IllegalStateException("Unable to delete photo", error); }
    }
}
