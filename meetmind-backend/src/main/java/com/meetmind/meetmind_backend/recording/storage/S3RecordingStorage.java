package com.meetmind.meetmind_backend.recording.storage;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HexFormat;

/**
 * Object-storage backend (AWS S3 or any S3-compatible service) selected with
 * {@code recording.storage.type=s3}.
 *
 * <p>A container filesystem is replaced on every deploy and is not shared between instances, so a
 * recording written to local disk is lost on the next release and invisible to a second node. This
 * implementation keeps the bytes in a bucket and downloads them into a cache directory only while
 * a tool needs a real file (ffmpeg, the transcription provider).
 *
 * <p>References are stored as {@code s3://bucket/key}. Startup verifies the bucket is reachable:
 * discovering a permissions problem when the first user finishes a meeting is far more expensive
 * than refusing to boot.
 */
@Component
@ConditionalOnProperty(name = "recording.storage.type", havingValue = "s3")
public class S3RecordingStorage implements RecordingStorage {

    private static final Logger log = LoggerFactory.getLogger(S3RecordingStorage.class);
    private static final String SCHEME = "s3://";

    private final String bucket;
    private final String region;
    private final String endpoint;
    private final String accessKey;
    private final String secretKey;
    private final String prefix;
    private final boolean pathStyle;

    private S3Client client;
    private Path cacheDir;

    public S3RecordingStorage(
            @Value("${recording.s3.bucket}") String bucket,
            @Value("${recording.s3.region:us-east-1}") String region,
            @Value("${recording.s3.endpoint:}") String endpoint,
            @Value("${recording.s3.access-key:}") String accessKey,
            @Value("${recording.s3.secret-key:}") String secretKey,
            @Value("${recording.s3.prefix:recordings/}") String prefix,
            @Value("${recording.s3.path-style:false}") boolean pathStyle) {
        this.bucket = bucket;
        this.region = region;
        this.endpoint = endpoint;
        this.accessKey = accessKey;
        this.secretKey = secretKey;
        this.prefix = prefix == null || prefix.isBlank() ? "recordings/"
                : (prefix.endsWith("/") ? prefix : prefix + "/");
        this.pathStyle = pathStyle;
    }

    @PostConstruct
    void init() throws IOException {
        var builder = S3Client.builder()
                .region(Region.of(region))
                .forcePathStyle(pathStyle);

        // Static keys are the norm on managed platforms; falling back to the default provider
        // chain keeps IAM roles / environment credentials working on AWS.
        builder.credentialsProvider(accessKey.isBlank() || secretKey.isBlank()
                ? DefaultCredentialsProvider.create()
                : StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKey, secretKey)));

        if (endpoint != null && !endpoint.isBlank()) {
            builder.endpointOverride(URI.create(endpoint));
        }

        client = builder.build();
        cacheDir = Files.createDirectories(
                Path.of(System.getProperty("java.io.tmpdir"), "meetmind-recordings"));

        try {
            client.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
        } catch (Exception e) {
            throw new IllegalStateException("Object storage bucket '" + bucket + "' is not reachable at "
                    + (endpoint == null || endpoint.isBlank() ? "AWS S3" : endpoint) + ": " + e.getMessage(), e);
        }
        log.info("Recording storage: {}", describe());
    }

    @Override
    public String store(Long recordingId, String extension, InputStream data) throws IOException {
        Path temp = Files.createTempFile(cacheDir, "upload-" + recordingId + "-", "." + extension);
        try {
            Files.copy(data, temp, StandardCopyOption.REPLACE_EXISTING);
            String key = prefix + recordingId + "." + extension;
            client.putObject(PutObjectRequest.builder()
                    .bucket(bucket)
                    .key(key)
                    .contentType(contentType(extension))
                    .build(), RequestBody.fromFile(temp));
            return SCHEME + bucket + "/" + key;
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    @Override
    public String storeDerived(String reference, String suffix, Path localFile) throws IOException {
        String baseKey = keyOf(reference);
        int dot = baseKey.lastIndexOf('.');
        String key = (dot > 0 ? baseKey.substring(0, dot) : baseKey) + suffix;
        client.putObject(PutObjectRequest.builder()
                .bucket(bucket)
                .key(key)
                .contentType(contentType(suffix))
                .build(), RequestBody.fromFile(localFile));
        return SCHEME + bucket + "/" + key;
    }

    @Override
    public Path localCopy(String reference) throws IOException {
        if (reference == null || reference.isBlank()) {
            throw new IOException("Recording reference is empty");
        }
        if (!reference.startsWith(SCHEME)) {
            // Rows written before object storage existed hold local paths; on this deployment the
            // bytes are not there, and downloading from a local path would be meaningless.
            Path legacy = Path.of(reference);
            if (Files.isRegularFile(legacy)) {
                return legacy;
            }
            throw new IOException("Recording " + reference + " is not an object-storage reference and "
                    + "does not exist on this host");
        }

        Path cached = cacheDir.resolve(cacheName(reference));
        if (Files.isRegularFile(cached) && Files.size(cached) > 0L) {
            return cached;
        }
        String key = keyOf(reference);
        try (InputStream in = client.getObject(GetObjectRequest.builder()
                .bucket(bucket)
                .key(key)
                .build())) {
            Files.copy(in, cached, StandardCopyOption.REPLACE_EXISTING);
        } catch (NoSuchKeyException e) {
            throw new IOException("Recording object does not exist: " + key);
        }
        if (Files.size(cached) == 0L) {
            Files.deleteIfExists(cached);
            throw new IOException("Recording object is empty: " + key);
        }
        return cached;
    }

    @Override
    public boolean exists(String reference) {
        if (reference == null || reference.isBlank() || !reference.startsWith(SCHEME)) {
            return false;
        }
        try {
            client.headObject(HeadObjectRequest.builder()
                    .bucket(bucket)
                    .key(keyOf(reference))
                    .build());
            return true;
        } catch (NoSuchKeyException e) {
            return false;
        } catch (S3Exception e) {
            return false;
        } catch (Exception e) {
            log.warn("Could not verify recording object {}: {}", reference, e.getMessage());
            return false;
        }
    }

    @Override
    public void delete(String reference) {
        if (reference == null || reference.isBlank() || !reference.startsWith(SCHEME)) {
            return;
        }
        try {
            String key = keyOf(reference);
            client.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).build());
            Files.deleteIfExists(cacheDir.resolve(cacheName(reference)));
        } catch (Exception e) {
            log.warn("Could not delete recording object {}: {}", reference, e.getMessage());
        }
    }

    @Override
    public String describe() {
        return "s3:" + bucket + "/" + prefix + " (region " + region
                + (endpoint == null || endpoint.isBlank() ? "" : ", endpoint " + endpoint) + ")";
    }

    /** Extracts the object key from {@code s3://bucket/key}, rejecting a different bucket. */
    private String keyOf(String reference) {
        if (!reference.startsWith(SCHEME)) {
            throw new IllegalArgumentException("Not an object-storage reference: " + reference);
        }
        String withoutScheme = reference.substring(SCHEME.length());
        int slash = withoutScheme.indexOf('/');
        if (slash <= 0) {
            throw new IllegalArgumentException("Malformed object-storage reference: " + reference);
        }
        String refBucket = withoutScheme.substring(0, slash);
        if (!refBucket.equals(bucket)) {
            throw new IllegalArgumentException("Reference points at another bucket: " + refBucket);
        }
        String key = withoutScheme.substring(slash + 1);
        if (key.isBlank() || key.contains("..")) {
            throw new IllegalArgumentException("Malformed object key: " + key);
        }
        return key;
    }

    /** Cache file name derived from the reference, so two objects can never share a file. */
    private String cacheName(String reference) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(reference.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            String hash = HexFormat.of().formatHex(digest).substring(0, 16);
            String key = keyOf(reference);
            String base = key.substring(key.lastIndexOf('/') + 1).replaceAll("[^A-Za-z0-9._-]", "_");
            return hash + "-" + base;
        } catch (Exception e) {
            throw new IllegalStateException("Cannot derive a cache name for " + reference, e);
        }
    }

    private String contentType(String extension) {
        String ext = extension == null ? "" : extension.toLowerCase().replace(".", "");
        return switch (ext) {
            case "wav" -> "audio/wav";
            case "mp3" -> "audio/mpeg";
            case "m4a" -> "audio/mp4";
            case "mp4" -> "video/mp4";
            case "webm" -> "audio/webm";
            case "ogg" -> "audio/ogg";
            default -> "application/octet-stream";
        };
    }
}