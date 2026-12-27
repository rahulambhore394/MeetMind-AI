package com.meetmind.meetmind_backend.transcription;

import com.meetmind.meetmind_backend.meeting.MeetingRepository;
import com.meetmind.meetmind_backend.participant.ParticipantRepository;
import com.meetmind.meetmind_backend.recording.MeetingRecording;
import com.meetmind.meetmind_backend.recording.RecordingRepository;
import com.meetmind.meetmind_backend.recording.RecordingStatus;
import com.meetmind.meetmind_backend.user.User;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class TranscriptionService {

    private static final Logger log = LoggerFactory.getLogger(TranscriptionService.class);

    private final TranscriptionProvider provider;
    private final TranscriptRepository transcriptRepository;
    private final TranscriptSegmentRepository segmentRepository;
    private final RecordingRepository recordingRepository;
    private final MeetingRepository meetingRepository;
    private final ParticipantRepository participantRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final SimpMessagingTemplate messagingTemplate;
    private final com.meetmind.meetmind_backend.recording.storage.RecordingStorage recordingStorage;

    /**
     * Used for the FAILED downgrade so it always runs inside a transaction. {@code triggerTranscription()}
     * calls {@code transcribe()} on the same bean, which Spring's proxy does not intercept, so an
     * ambient transaction is not guaranteed and a bulk JPQL update would otherwise throw.
     */
    private final TransactionTemplate transactionTemplate;

    /**
     * Recordings currently being transcribed by this instance. Two entry points can start the same
     * recording (an explicit trigger plus the asynchronous pipeline); without this guard both run
     * concurrently, and the loser can overwrite a successful transcript with a failure.
     */
    private final Set<Long> inFlightRecordings = ConcurrentHashMap.newKeySet();

    public TranscriptionService(
            TranscriptionProvider provider,
            TranscriptRepository transcriptRepository,
            TranscriptSegmentRepository segmentRepository,
            RecordingRepository recordingRepository,
            MeetingRepository meetingRepository,
            ParticipantRepository participantRepository,
            ApplicationEventPublisher eventPublisher,
            SimpMessagingTemplate messagingTemplate,
            PlatformTransactionManager transactionManager,
            com.meetmind.meetmind_backend.recording.storage.RecordingStorage recordingStorage
    ) {
        this.provider = provider;
        this.transcriptRepository = transcriptRepository;
        this.segmentRepository = segmentRepository;
        this.recordingRepository = recordingRepository;
        this.meetingRepository = meetingRepository;
        this.participantRepository = participantRepository;
        this.eventPublisher = eventPublisher;
        this.messagingTemplate = messagingTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.recordingStorage = recordingStorage;
    }

    /**
     * Entry point called by TranscriptionConsumer.
     * Idempotent: if a COMPLETED transcript already exists for this recordingId, skip.
     *
     * <p>Deliberately NOT wrapped in a single transaction. A provider call can take minutes, and
     * holding one transaction (plus its pooled connection) for that long meant nothing was
     * committed until the very end: clients polling the REST API never saw PROCESSING and the
     * recording row stayed at READY_FOR_TRANSCRIPTION. Each database step now commits on its own.
     */
    public MeetingTranscript transcribe(Long recordingId, Long meetingId, String storagePath, String language) {

        // Single-flight guard: drop a duplicate request for a recording that is already running here.
        if (!inFlightRecordings.add(recordingId)) {
            log.info("TranscriptionService: recording {} is already being transcribed — ignoring duplicate request", recordingId);
            MeetingTranscript existing = transcriptRepository.findByRecordingId(recordingId).orElse(null);
            if (existing != null) {
                throw new AlreadyTranscribedException(existing);
            }
            return null;
        }

        try {
            return doTranscribe(recordingId, meetingId, storagePath, language);
        } finally {
            inFlightRecordings.remove(recordingId);
        }
    }

    private MeetingTranscript doTranscribe(Long recordingId, Long meetingId, String storagePath, String language) {

        // Idempotency: skip if already successfully transcribed
        transcriptRepository.findByRecordingId(recordingId).ifPresent(existing -> {
            if (existing.getStatus() == TranscriptionStatus.COMPLETED) {
                log.info("TranscriptionService: recording {} already transcribed (transcript {}). Skipping.",
                        recordingId, existing.getId());
                throw new AlreadyTranscribedException(existing);
            }
        });

        // Resolve or create the transcript record and advertise PROCESSING in one short
        // transaction, so the row is visible to clients before the long provider call starts.
        final String transcriptLanguage = language != null ? language : "en";
        MeetingTranscript transcript = transactionTemplate.execute(tx -> transcriptRepository
                .findByRecordingId(recordingId)
                .orElseGet(() -> {
                    MeetingTranscript created = new MeetingTranscript();
                    created.setMeetingId(meetingId);
                    created.setRecordingId(recordingId);
                    created.setLanguage(transcriptLanguage);
                    created.setStatus(TranscriptionStatus.PENDING);
                    created.setProviderName(provider.providerName());
                    return transcriptRepository.save(created);
                }));
        if (transcript == null) {
            throw new IllegalStateException("Could not create a transcript row for recording " + recordingId);
        }

        transcript.setStatus(TranscriptionStatus.PROCESSING);
        transcript.setProviderName(provider.providerName());
        transcript = transcriptRepository.save(transcript);

        notifyStatusUpdate(transcript.getRecordingId(), transcript.getMeetingId(), RecordingStatus.TRANSCRIPTION_PROCESSING);

        log.info("TranscriptionService: Starting transcription — recordingId={}, meetingId={}, language={}, provider={}",
                recordingId, meetingId, language, provider.providerName());

        // Validate audio file. The storage backend resolves the reference and downloads it when the
        // bytes live in object storage, so the provider always receives a real file.
        if (storagePath == null || storagePath.isBlank()) {
            return fail(transcript, "Storage path is null or empty");
        }

        Path audioPath;
        try {
            audioPath = recordingStorage.localCopy(storagePath);
        } catch (Exception e) {
            return fail(transcript, "Audio file is not available: " + e.getMessage());
        }

        if (Files.isDirectory(audioPath)) {
            return fail(transcript, "Storage path points to a directory, not a file: " + storagePath);
        }

        try {
            long fileSize = Files.size(audioPath);
            if (fileSize == 0) {
                return fail(transcript, "Audio file is empty (0 bytes): " + storagePath);
            }
        } catch (Exception e) {
            return fail(transcript, "Cannot read file size: " + e.getMessage());
        }

        // Run transcription
        try {
            TranscriptionResult result = provider.transcribe(audioPath, language != null ? language : "en");
            return persistSuccess(transcript, result);
        } catch (TranscriptionException e) {
            log.error("TranscriptionService: Provider failure for recording {} — {}", recordingId, e.getMessage());
            return fail(transcript, e.getMessage());
        }
    }

    private MeetingTranscript persistSuccess(MeetingTranscript transcript, TranscriptionResult result) {
        final Long transcriptId = transcript.getId();
        MeetingTranscript saved = transactionTemplate.execute(tx -> writeSuccess(transcriptId, result));

        if (saved == null) {
            return fail(transcript, "Could not persist a successful transcription result");
        }

        notifyStatusUpdate(saved.getRecordingId(), saved.getMeetingId(), RecordingStatus.COMPLETED);

        int segmentCount = result.getSegments() == null ? 0 : result.getSegments().size();
        log.info("TranscriptionService: Transcription COMPLETED — transcriptId={}, segments={}, chars={}",
                saved.getId(), segmentCount, saved.getFullText() == null ? 0 : saved.getFullText().length());

        // Publish completion event for downstream consumers (Kafka)
        eventPublisher.publishEvent(new SpringTranscriptionCompletedEvent(
                this,
                saved.getId(),
                saved.getMeetingId(),
                saved.getRecordingId(),
                segmentCount,
                saved.getLanguage(),
                true
        ));

        return saved;
    }

    /**
     * Replaces the segments and completes the transcript atomically, so a failure halfway through
     * cannot leave a COMPLETED transcript with a truncated segment list.
     */
    private MeetingTranscript writeSuccess(Long transcriptId, TranscriptionResult result) {
        // Delete any stale segments from a previous failed attempt
        segmentRepository.deleteByTranscriptId(transcriptId);

        List<TranscriptSegment> savedSegments = new ArrayList<>();
        List<TranscriptionResult.SegmentData> resultSegments =
                result.getSegments() == null ? List.of() : result.getSegments();

        for (int i = 0; i < resultSegments.size(); i++) {
            TranscriptionResult.SegmentData data = resultSegments.get(i);
            TranscriptSegment segment = new TranscriptSegment();
            segment.setTranscriptId(transcriptId);
            segment.setSegmentIndex(i);
            segment.setText(data.getText());
            segment.setStartMs(data.getStartMs());
            segment.setEndMs(data.getEndMs());
            segment.setSpeaker(data.getSpeaker());
            segment.setConfidence(data.getConfidence());
            savedSegments.add(segmentRepository.save(segment));
        }

        // Assemble full text
        StringBuilder fullText = new StringBuilder();
        for (TranscriptSegment s : savedSegments) {
            if (!fullText.isEmpty()) fullText.append(" ");
            fullText.append(s.getText());
        }

        MeetingTranscript current = transcriptRepository.findById(transcriptId).orElseThrow(
                () -> new IllegalStateException("Transcript disappeared while persisting: " + transcriptId));
        current.setStatus(TranscriptionStatus.COMPLETED);
        current.setFullText(fullText.toString().trim());
        current.setCompletedAt(LocalDateTime.now());
        return transcriptRepository.save(current);
    }

    private MeetingTranscript fail(MeetingTranscript transcript, String reason) {
        // error_message is VARCHAR(1000); an over-long provider message would fail the UPDATE and
        // leave the transcript stuck in PROCESSING.
        String safeReason = (reason == null || reason.isBlank()) ? "Transcription failed" : reason.trim();
        if (safeReason.length() > 1000) {
            safeReason = safeReason.substring(0, 997) + "...";
        }

        // Never downgrade a transcript that another (concurrent) attempt already completed.
        Long transcriptId = transcript.getId();
        final String storedReason = safeReason;
        Integer downgraded = transactionTemplate.execute(status -> transcriptRepository.markFailedUnlessCompleted(
                transcriptId,
                storedReason,
                LocalDateTime.now(),
                TranscriptionStatus.FAILED,
                TranscriptionStatus.COMPLETED));

        if (downgraded == null || downgraded == 0) {
            log.warn("TranscriptionService: ignoring failure for transcript {} because it is already "
                    + "COMPLETED — reason was: {}", transcriptId, storedReason);
            return transcriptRepository.findById(transcriptId).orElse(transcript);
        }

        // The bulk update above already wrote status, reason and completion time, so re-read the
        // row instead of saving a stale detached copy over it.
        MeetingTranscript failed = transcriptRepository.findById(transcriptId).orElse(transcript);

        notifyStatusUpdate(failed.getRecordingId(), failed.getMeetingId(), RecordingStatus.FAILED);

        log.warn("TranscriptionService: Transcription FAILED — transcriptId={}, reason={}", transcriptId, storedReason);

        eventPublisher.publishEvent(new SpringTranscriptionCompletedEvent(
                this,
                failed.getId(),
                failed.getMeetingId(),
                failed.getRecordingId(),
                0,
                failed.getLanguage(),
                false
        ));

        return failed;
    }

    private void notifyStatusUpdate(Long recordingId, Long meetingId, RecordingStatus status) {
        messagingTemplate.convertAndSend(
                "/topic/meetings/" + meetingId + "/recordings",
                Map.of(
                        "type", "RECORDING_STATUS_UPDATE",
                        "recordingId", recordingId,
                        "meetingId", meetingId,
                        "status", status.name(),
                        "timestamp", System.currentTimeMillis()
                )
        );

        // Broadcasting alone only reaches clients that are still subscribed. The recording row is
        // what GET /recordings returns, so without persisting it a reconnected or freshly opened
        // client keeps seeing READY_FOR_TRANSCRIPTION and never learns the outcome.
        persistRecordingStatus(recordingId, status);
    }

    private void persistRecordingStatus(Long recordingId, RecordingStatus status) {
        if (recordingId == null) {
            return;
        }
        // Each status write commits immediately and independently of any caller. Without this a
        // status set inside a long-running transaction would stay invisible until the end.
        transactionTemplate.executeWithoutResult(tx -> recordingRepository.findById(recordingId)
                .ifPresent(recording -> {
                    RecordingStatus current = recording.getStatus();
                    // A late duplicate event must not resurrect a recording that already finished,
                    // and a stale retry must not overwrite the outcome of a newer attempt.
                    if (current == RecordingStatus.COMPLETED || current == RecordingStatus.FAILED) {
                        log.debug("TranscriptionService: keeping recording {} at terminal status {} (ignoring {})",
                                recordingId, current, status);
                        return;
                    }
                    if (current != status) {
                        recording.setStatus(status);
                        recordingRepository.save(recording);
                    }
                }));
    }

    // --- Read operations ---

    public List<MeetingTranscript> listTranscripts(Long meetingId, User user) {
        verifyAccess(meetingId, user.getId());
        return transcriptRepository.findByMeetingId(meetingId);
    }

    public TranscriptDetailView getTranscript(Long meetingId, Long transcriptId, User user) {
        verifyAccess(meetingId, user.getId());

        MeetingTranscript transcript = transcriptRepository.findById(transcriptId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Transcript not found"));

        if (!transcript.getMeetingId().equals(meetingId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Transcript does not belong to this meeting");
        }

        List<TranscriptSegment> segments = segmentRepository.findByTranscriptIdOrderBySegmentIndex(transcriptId);
        return new TranscriptDetailView(transcript, segments);
    }

    public TranscriptDetailView getLatestTranscript(Long meetingId, User user) {
        verifyAccess(meetingId, user.getId());

        List<MeetingTranscript> list = transcriptRepository.findByMeetingId(meetingId);
        if (list.isEmpty()) {
            return new TranscriptDetailView(null, List.of());
        }

        MeetingTranscript latest = list.stream().max(Comparator.comparing(MeetingTranscript::getId)).orElse(list.get(0));
        List<TranscriptSegment> segments = segmentRepository.findByTranscriptIdOrderBySegmentIndex(latest.getId());
        return new TranscriptDetailView(latest, segments);
    }

    public String exportTranscriptText(Long meetingId, User user) {
        verifyAccess(meetingId, user.getId());

        com.meetmind.meetmind_backend.meeting.Meeting meeting = meetingRepository.findById(meetingId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Meeting not found"));

        TranscriptDetailView detail = getLatestTranscript(meetingId, user);
        StringBuilder sb = new StringBuilder();
        sb.append("====================================================\n");
        sb.append("MEETMIND AI — MEETING TRANSCRIPT\n");
        sb.append("Meeting: ").append(meeting.getTitle()).append("\n");
        sb.append("Meeting Code: ").append(meeting.getMeetingCode()).append("\n");
        sb.append("Host: ").append(meeting.getHost().getName()).append("\n");
        sb.append("Exported At: ").append(LocalDateTime.now()).append("\n");
        sb.append("====================================================\n\n");

        if (detail.segments() == null || detail.segments().isEmpty()) {
            sb.append("No spoken transcript segments were recorded for this meeting.\n");
        } else {
            DateTimeFormatter timeFmt = DateTimeFormatter.ofPattern("HH:mm:ss");
            for (TranscriptSegment seg : detail.segments()) {
                String timeStr = "00:00:00";
                if (seg.getStartMs() > 0) {
                    Instant instant = Instant.ofEpochMilli(seg.getStartMs());
                    timeStr = instant.atZone(ZoneId.systemDefault()).format(timeFmt);
                }
                sb.append("[").append(timeStr).append("] ")
                  .append(seg.getSpeaker() != null ? seg.getSpeaker() : "Speaker")
                  .append(": ")
                  .append(seg.getText())
                  .append("\n\n");
            }
        }
        return sb.toString();
    }

    /**
     * Manually trigger transcription for a recording (host only).
     * Used for reprocessing or when the automatic Kafka trigger was missed.
     */
    public MeetingTranscript triggerTranscription(Long meetingId, Long recordingId, String language, User user) {
        com.meetmind.meetmind_backend.meeting.Meeting meeting = meetingRepository.findById(meetingId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Meeting not found"));

        if (!meeting.getHost().getId().equals(user.getId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the meeting host can trigger transcription");
        }

        MeetingRecording recording = recordingRepository.findById(recordingId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Recording not found"));

        if (!recording.getMeetingId().equals(meetingId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Recording does not belong to this meeting");
        }

        String resolvedLanguage = (language != null && !language.isBlank()) ? language : "en";
        MeetingTranscript existing = transcriptRepository.findByRecordingId(recordingId).orElse(null);

        // Re-triggering a finished or in-flight transcription is not an error: report the current state.
        if (existing != null && existing.getStatus() == TranscriptionStatus.COMPLETED) {
            log.info("TranscriptionService: recording {} already transcribed (transcript {})",
                    recordingId, existing.getId());
            return existing;
        }
        if (existing != null && existing.getStatus() == TranscriptionStatus.PROCESSING) {
            log.info("TranscriptionService: recording {} has a transcription in progress (transcript {})",
                    recordingId, existing.getId());
            return existing;
        }

        // Create the row now so the caller gets an id, then transcribe in the background: a long
        // recording takes minutes and would otherwise exceed the client's HTTP timeout.
        MeetingTranscript transcript = existing;
        if (transcript == null) {
            transcript = new MeetingTranscript();
            transcript.setMeetingId(meetingId);
            transcript.setRecordingId(recordingId);
            transcript.setLanguage(resolvedLanguage);
            transcript.setStatus(TranscriptionStatus.PENDING);
            transcript.setProviderName(provider.providerName());
            transcript = transcriptRepository.save(transcript);
        }

        final String storagePath = recording.getStoragePath();
        CompletableFuture.runAsync(() -> {
            try {
                transcribe(recordingId, meetingId, storagePath, resolvedLanguage);
            } catch (AlreadyTranscribedException e) {
                log.info("TranscriptionService: recording {} was already transcribed", recordingId);
            } catch (Exception e) {
                log.error("TranscriptionService: background transcription failed for recording {}: {}",
                        recordingId, e.getMessage(), e);
            }
        });

        return transcript;
    }

    private void verifyAccess(Long meetingId, Long userId) {
        boolean isMeetingPresent = meetingRepository.existsById(meetingId);
        if (!isMeetingPresent) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Meeting not found");
        }
        boolean isHost = meetingRepository.findById(meetingId)
                .map(m -> m.getHost().getId().equals(userId))
                .orElse(false);
        boolean isParticipant = participantRepository.existsByMeetingIdAndUserId(meetingId, userId);
        if (!isHost && !isParticipant) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied");
        }
    }

    /**
     * Internal sentinel used to break out of the transcribe() flow cleanly when
     * idempotency check passes — not propagated to callers.
     */
    static class AlreadyTranscribedException extends RuntimeException {
        private final MeetingTranscript transcript;
        AlreadyTranscribedException(MeetingTranscript t) {
            super("Already transcribed");
            this.transcript = t;
        }
        MeetingTranscript getTranscript() { return transcript; }
    }

    /**
     * Combined view object for API responses — transcript + ordered segments.
     */
    public record TranscriptDetailView(MeetingTranscript transcript, List<TranscriptSegment> segments) {}
}
