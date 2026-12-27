package com.meetmind.meetmind_backend.recording;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Prepares an uploaded recording for transcription.
 *
 * <p>Everything reported here is measured from the uploaded file. Transcoding to 16 kHz mono is
 * performed only when ffmpeg is actually available — the pipeline never pretends to have
 * normalised audio it left untouched. The transcription provider reads the whole recording and
 * produces its own timestamps, so splitting the file into chunk rows is not required.
 */
@Service
public class RecordingProcessingService {
    private static final Logger log = LoggerFactory.getLogger(RecordingProcessingService.class);

    private final RecordingRepository recordingRepository;
    private final AudioMetadataRepository metadataRepository;
    private final SimpMessagingTemplate messagingTemplate;
    private final ApplicationEventPublisher eventPublisher;
    private final com.meetmind.meetmind_backend.recording.storage.RecordingStorage recordingStorage;

    /**
     * ffmpeg is optional. When it is not installed the uploaded file is transcribed as received,
     * which works for every format the configured provider can decode.
     */
    @Value("${recording.ffmpeg-path:ffmpeg}")
    private String ffmpegPath;

    private volatile Boolean ffmpegAvailable;

    public RecordingProcessingService(RecordingRepository recordingRepository,
                                      AudioMetadataRepository metadataRepository,
                                      SimpMessagingTemplate messagingTemplate,
                                      ApplicationEventPublisher eventPublisher,
                                      com.meetmind.meetmind_backend.recording.storage.RecordingStorage recordingStorage) {
        this.recordingRepository = recordingRepository;
        this.metadataRepository = metadataRepository;
        this.messagingTemplate = messagingTemplate;
        this.eventPublisher = eventPublisher;
        this.recordingStorage = recordingStorage;
    }

    public void processRecording(Long recordingId) {
        MeetingRecording recording = recordingRepository.findById(recordingId)
                .orElseThrow(() -> new IllegalStateException("Recording not found: " + recordingId));

        log.info("Starting audio processing pipeline for recording: {}", recordingId);
        updateStatus(recording, RecordingStatus.AUDIO_PREPARING);

        Path source;
        try {
            source = requireAudioFile(recording);
        } catch (IllegalStateException e) {
            fail(recording, e.getMessage());
            return;
        }

        AudioFileInspector.AudioInfo info;
        try {
            info = AudioFileInspector.inspect(source);
        } catch (IOException e) {
            fail(recording, "Cannot read audio file: " + e.getMessage());
            return;
        }

        saveMetadata(recordingId, info);
        log.info("Recording {} inspected: format={} codec={} sampleRate={} channels={} durationMs={} size={}B",
                recordingId, info.format(), info.codec(), info.sampleRate(), info.channels(),
                info.durationMs(), info.sizeBytes());

        // The wall-clock duration taken at stop is usually 0 because clients upload immediately
        // after stopping. The audio itself is the authoritative length, so use it when known.
        if (info.durationMs() != null && info.durationMs() > 0) {
            long seconds = Math.max(1L, info.durationMs() / 1000L);
            if (!Long.valueOf(seconds).equals(recording.getDuration())) {
                recording.setDuration(seconds);
            }
        }

        updateStatus(recording, RecordingStatus.PROCESSING);
        String effectiveReference = normaliseIfPossible(recording, source, info);

        updateStatus(recording, RecordingStatus.AUDIO_CHUNKING);
        log.info("Recording {} requires no chunk files: the provider transcribes the full audio and "
                + "returns its own segment timestamps", recordingId);

        updateStatus(recording, RecordingStatus.READY_FOR_TRANSCRIPTION);
        log.info("Recording {} is now READY_FOR_TRANSCRIPTION (source: {})", recordingId, effectiveReference);

        eventPublisher.publishEvent(new SpringRecordingReadyForTranscriptionEvent(
                this,
                recording.getId(),
                recording.getMeetingId(),
                effectiveReference,
                "en"
        ));
    }

    private Path requireAudioFile(MeetingRecording recording) {
        String storagePath = recording.getStoragePath();
        if (storagePath == null || storagePath.isBlank()) {
            throw new IllegalStateException("Recording has no stored audio file");
        }

        // The storage backend hands back a readable local file, downloading from object storage
        // when the bytes live there. Every check below then runs against real content.
        Path path;
        try {
            path = recordingStorage.localCopy(storagePath);
        } catch (IOException e) {
            throw new IllegalStateException("Audio file is not available: " + e.getMessage());
        }
        if (Files.isDirectory(path)) {
            throw new IllegalStateException("Storage path is a directory, not a file: " + storagePath);
        }
        if (!Files.isReadable(path)) {
            throw new IllegalStateException("Audio file is not readable: " + storagePath);
        }
        try {
            if (Files.size(path) == 0L) {
                throw new IllegalStateException("Audio file is empty (0 bytes): " + storagePath);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read audio file size: " + e.getMessage());
        }
        return path;
    }

    /**
     * Returns the reference the transcription step should read.
     *
     * <p>Falls back to the original upload whenever transcoding is impossible, so a missing ffmpeg
     * degrades the audio quality of the pipeline instead of breaking it. A successful normalisation
     * is stored through the storage backend: the following stage may run on another instance, and a
     * temporary file on this one would not exist there.
     */
    private String normaliseIfPossible(MeetingRecording recording, Path source, AudioFileInspector.AudioInfo info) {
        Long recordingId = recording.getId();
        String original = recording.getStoragePath();

        if ("pcm".equals(info.codec())
                && Integer.valueOf(16_000).equals(info.sampleRate())
                && Integer.valueOf(1).equals(info.channels())) {
            log.info("Recording {} is already 16 kHz mono PCM; no normalisation needed", recordingId);
            return original;
        }

        if (!isFfmpegAvailable()) {
            log.info("ffmpeg is not available (recording.ffmpeg-path={}); transcribing the uploaded file "
                    + "as received for recording {}", ffmpegPath, recordingId);
            return original;
        }

        Path target = source.resolveSibling(stripExtension(source.getFileName().toString()) + ".16k-mono.wav");
        try {
            Process process = new ProcessBuilder(
                    ffmpegPath, "-y", "-i", source.toString(),
                    "-vn", "-ac", "1", "-ar", "16000", target.toString())
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();

            if (!process.waitFor(30, TimeUnit.MINUTES)) {
                process.destroyForcibly();
                log.warn("ffmpeg timed out while normalising recording {}; using the original file", recordingId);
                return original;
            }
            if (process.exitValue() != 0 || !Files.exists(target) || Files.size(target) == 0L) {
                log.warn("ffmpeg could not normalise recording {} (exit {}); using the original file",
                        recordingId, process.exitValue());
                return original;
            }
            String derived = recordingStorage.storeDerived(original, ".16k-mono.wav", target);
            log.info("Audio normalised to 16 kHz mono for recording {}: {}", recordingId, derived);
            return derived;
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.warn("ffmpeg normalisation failed for recording {}: {}; using the original file",
                    recordingId, e.getMessage());
            return original;
        }
    }

    private boolean isFfmpegAvailable() {
        Boolean cached = ffmpegAvailable;
        if (cached != null) {
            return cached;
        }
        boolean available;
        try {
            Process probe = new ProcessBuilder(ffmpegPath, "-version")
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            available = probe.waitFor(10, TimeUnit.SECONDS) && probe.exitValue() == 0;
            if (!available) {
                probe.destroyForcibly();
            }
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            available = false;
        }
        ffmpegAvailable = available;
        return available;
    }

    private void saveMetadata(Long recordingId, AudioFileInspector.AudioInfo info) {
        AudioMetadata metadata = metadataRepository.findById(recordingId).orElseGet(AudioMetadata::new);
        metadata.setRecordingId(recordingId);
        metadata.setFormat(info.format());
        metadata.setCodec(info.codec());
        metadata.setSampleRate(info.sampleRate());
        metadata.setChannels(info.channels());
        metadata.setBitRate(info.bitRate());
        metadata.setDurationMs(info.durationMs());
        metadataRepository.save(metadata);
    }

    private void fail(MeetingRecording recording, String reason) {
        log.error("Recording {} processing failed: {}", recording.getId(), reason);
        updateStatus(recording, RecordingStatus.FAILED);
    }

    private void updateStatus(MeetingRecording recording, RecordingStatus status) {
        recording.setStatus(status);
        recordingRepository.save(recording);

        messagingTemplate.convertAndSend(
                "/topic/meetings/" + recording.getMeetingId() + "/recordings",
                Map.of(
                        "type", "RECORDING_STATUS_UPDATE",
                        "recordingId", recording.getId(),
                        "status", status.name(),
                        "timestamp", System.currentTimeMillis()
                )
        );
    }

    private String stripExtension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }
}
