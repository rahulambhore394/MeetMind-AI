package com.meetmind.meetmind_backend.recording.storage;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Filesystem-backed storage: the default for local compose runs and single-node deployments.
 *
 * <p>References are plain file names relative to {@code recording.storage-dir}. Rows written before
 * this abstraction existed hold absolute paths; both shapes resolve, so an existing database keeps
 * playing without a migration.
 */
@Component
@ConditionalOnProperty(name = "recording.storage.type", havingValue = "local", matchIfMissing = true)
public class LocalRecordingStorage implements RecordingStorage {

    private static final Logger log = LoggerFactory.getLogger(LocalRecordingStorage.class);

    private final String configuredDir;
    private volatile Path root;

    public LocalRecordingStorage(@Value("${recording.storage-dir:uploads/recordings}") String configuredDir) {
        this.configuredDir = configuredDir;
    }

    @PostConstruct
    void init() throws IOException {
        root = Path.of(configuredDir).toAbsolutePath().normalize();
        Files.createDirectories(root);
        log.info("Recording storage: {}", describe());
    }

    @Override
    public String store(Long recordingId, String extension, InputStream data) throws IOException {
        String name = recordingId + "." + extension;
        Path target = root.resolve(name).normalize();
        Files.copy(data, target, StandardCopyOption.REPLACE_EXISTING);
        return name;
    }

    @Override
    public String storeDerived(String reference, String suffix, Path localFile) throws IOException {
        Path derived = resolve(reference);
        // The ffmpeg step already wrote the derived file next to its source, so it is inside the
        // root and only needs to be named. Anything outside (a remote download) is copied in.
        if (localFile.toAbsolutePath().normalize().startsWith(root)) {
            return localFile.toAbsolutePath().normalize().toString();
        }
        String base = derived.getFileName().toString();
        int dot = base.lastIndexOf('.');
        String name = (dot > 0 ? base.substring(0, dot) : base) + suffix;
        Path target = root.resolve(name).normalize();
        Files.copy(localFile, target, StandardCopyOption.REPLACE_EXISTING);
        return target.toString();
    }

    @Override
    public Path localCopy(String reference) throws IOException {
        Path path = resolve(reference);
        if (!Files.exists(path)) {
            throw new IOException("Recording file does not exist: " + reference);
        }
        if (Files.isDirectory(path)) {
            throw new IOException("Recording path is a directory: " + reference);
        }
        return path;
    }

    @Override
    public boolean exists(String reference) {
        if (reference == null || reference.isBlank()) {
            return false;
        }
        try {
            Path path = resolve(reference);
            return Files.isRegularFile(path) && Files.size(path) > 0L;
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public void delete(String reference) {
        try {
            Files.deleteIfExists(resolve(reference));
        } catch (Exception e) {
            log.warn("Could not delete recording {}: {}", reference, e.getMessage());
        }
    }

    @Override
    public String describe() {
        return "local:" + root;
    }

    /**
     * Resolves a reference and refuses anything outside the storage root, so a client-supplied
     * value cannot be used to probe (or serve) arbitrary files on the host.
     */
    private Path resolve(String reference) throws IOException {
        if (reference == null || reference.isBlank()) {
            throw new IOException("Recording reference is empty");
        }
        Path candidate = Path.of(reference);
        Path resolved = (candidate.isAbsolute() ? candidate : root.resolve(candidate)).toAbsolutePath().normalize();
        if (!resolved.startsWith(root)) {
            throw new IOException("Recording reference is outside the storage directory: " + reference);
        }
        return resolved;
    }
}