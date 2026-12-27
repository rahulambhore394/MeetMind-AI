package com.meetmind.meetmind_backend.recording.storage;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Round trip against a real S3-compatible endpoint.
 *
 * <p>Object storage is the one part of the recording pipeline that cannot be checked by the
 * ordinary suite: every unit test agrees with itself while the bucket name, the path style or the
 * credentials are wrong. The test therefore runs only when {@code S3_TEST_ENDPOINT} is set, which
 * is what the compose {@code s3} profile provides:
 *
 * <pre>
 *   docker compose --profile s3 up -d
 *   $env:S3_TEST_ENDPOINT = "http://localhost:9090"
 *   .\mvnw.cmd test -Dtest=S3RecordingStorageTest
 * </pre>
 */
@EnabledIfEnvironmentVariable(named = "S3_TEST_ENDPOINT", matches = ".+")
class S3RecordingStorageTest {

    private static final String BUCKET =
            System.getenv().getOrDefault("S3_TEST_BUCKET", "meetmind-recordings");

    private static S3RecordingStorage storage;

    @BeforeAll
    static void start() throws IOException {
        storage = new S3RecordingStorage(
                BUCKET,
                System.getenv().getOrDefault("S3_TEST_REGION", "us-east-1"),
                System.getenv("S3_TEST_ENDPOINT"),
                System.getenv().getOrDefault("S3_TEST_ACCESS_KEY", "foo"),
                System.getenv().getOrDefault("S3_TEST_SECRET_KEY", "bar"),
                "recordings/",
                true);
        // Fails the class instead of the first upload when the bucket is unreachable.
        storage.init();
    }

    @Test
    void storesReadsAndDeletesAnObjectUnderItsOwnReference() throws IOException {
        byte[] audio = "not really a wav, but the bytes have to survive".getBytes(StandardCharsets.UTF_8);
        long recordingId = 987_654_321L;

        String reference = storage.store(recordingId, "wav", new ByteArrayInputStream(audio));

        assertTrue(reference.startsWith("s3://" + BUCKET + "/recordings/"),
                "reference must point at the configured bucket and prefix: " + reference);
        assertTrue(reference.endsWith(recordingId + ".wav"), reference);
        assertTrue(storage.exists(reference));
        assertArrayEquals(audio, Files.readAllBytes(storage.localCopy(reference)));

        try {
            storage.delete(reference);
            assertFalse(storage.exists(reference), "deleted object must be gone");
        } finally {
            // A failed assertion above must not leave the object behind for the next run.
            storage.delete(reference);
        }
    }

    @Test
    void derivedObjectsSitBesideTheOriginal() throws IOException {
        String original = storage.store(111_222_333L, "wav",
                new ByteArrayInputStream("source".getBytes(StandardCharsets.UTF_8)));
        Path converted = Files.createTempFile("meetmind-test-", ".wav");
        Files.writeString(converted, "converted");

        try {
            String derived = storage.storeDerived(original, ".16k-mono.wav", converted);

            assertTrue(derived.endsWith("111222333.16k-mono.wav"), derived);
            assertTrue(storage.exists(derived));
            assertEqualsString("converted", storage.localCopy(derived));

            storage.delete(derived);
            storage.delete(original);
        } finally {
            Files.deleteIfExists(converted);
            storage.delete(original);
        }
    }

    @Test
    void rejectsReferencesPointingAtAnotherBucket() {
        assertThrows(IllegalArgumentException.class, () -> storage.localCopy("s3://someone-else/recordings/1.wav"));
        assertFalse(storage.exists("s3://someone-else/recordings/1.wav"));
        assertFalse(storage.exists("uploads/recordings/1.wav"), "a local path is not an object reference");
    }

    private static void assertEqualsString(String expected, Path file) throws IOException {
        String actual = Files.readString(file);
        assertNotNull(actual);
        assertTrue(expected.equals(actual), "expected " + expected + " but read " + actual);
    }
}