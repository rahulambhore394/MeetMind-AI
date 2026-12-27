package com.meetmind.meetmind_backend.recording;

import com.meetmind.meetmind_backend.event.SpringMeetingEndedEvent;
import com.meetmind.meetmind_backend.meeting.Meeting;
import com.meetmind.meetmind_backend.meeting.MeetingRepository;
import com.meetmind.meetmind_backend.meeting.MeetingStatus;
import com.meetmind.meetmind_backend.participant.ParticipantRepository;
import com.meetmind.meetmind_backend.user.User;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

@Service
public class RecordingService {
    private static final Logger log = LoggerFactory.getLogger(RecordingService.class);

    private final RecordingRepository recordingRepository;
    private final MeetingRepository meetingRepository;
    private final ParticipantRepository participantRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final com.meetmind.meetmind_backend.recording.storage.RecordingStorage recordingStorage;

    public RecordingService(
            RecordingRepository recordingRepository,
            MeetingRepository meetingRepository,
            ParticipantRepository participantRepository,
            ApplicationEventPublisher eventPublisher,
            com.meetmind.meetmind_backend.recording.storage.RecordingStorage recordingStorage
    ) {
        this.recordingRepository = recordingRepository;
        this.meetingRepository = meetingRepository;
        this.participantRepository = participantRepository;
        this.eventPublisher = eventPublisher;
        this.recordingStorage = recordingStorage;
    }

    public MeetingRecording startRecording(Long meetingId, User user) {
        Meeting meeting = getMeeting(meetingId);
        verifyHost(meeting, user.getId());

        if (meeting.getStatus() != MeetingStatus.LIVE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Meeting must be Live to record");
        }

        // Prevent repeated starts
        recordingRepository.findByMeetingIdAndStatus(meetingId, RecordingStatus.STARTED)
                .ifPresent(r -> {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "Recording already in progress for this meeting");
                });

        MeetingRecording recording = new MeetingRecording();
        recording.setMeetingId(meetingId);
        recording.setOwnerId(user.getId());
        recording.setStartedAt(LocalDateTime.now());
        recording.setStatus(RecordingStatus.STARTED);

        return recordingRepository.save(recording);
    }

    public MeetingRecording stopRecording(Long meetingId, Long recordingId, User user) {
        Meeting meeting = getMeeting(meetingId);
        verifyParticipantOrHost(meeting, user.getId());

        MeetingRecording recording = recordingRepository.findById(recordingId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Recording not found"));

        if (!recording.getMeetingId().equals(meetingId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Recording does not belong to this meeting");
        }

        if (recording.getStatus() != RecordingStatus.STARTED) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Recording is not active");
        }

        recording.setEndedAt(LocalDateTime.now());
        recording.setDuration(Duration.between(recording.getStartedAt(), recording.getEndedAt()).toSeconds());
        recording.setStatus(RecordingStatus.PROCESSING);

        return recordingRepository.save(recording);
    }

    public MeetingRecording uploadRecordingFile(Long meetingId, Long recordingId, MultipartFile file, User user) throws IOException {
        Meeting meeting = getMeeting(meetingId);
        verifyParticipantOrHost(meeting, user.getId());

        MeetingRecording recording = recordingRepository.findById(recordingId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Recording not found"));

        if (!recording.getMeetingId().equals(meetingId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Recording does not belong to this meeting");
        }

        if (recording.getStatus() != RecordingStatus.PROCESSING) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Recording status must be PROCESSING to upload file");
        }

        if (file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cannot upload empty file");
        }

        // The bytes go wherever the configured storage backend keeps them (a local directory in
        // development, an object store in production) and the row keeps only the reference.
        String extension = getFileExtension(file.getOriginalFilename());
        String reference = recordingStorage.store(recordingId, extension, file.getInputStream());

        recording.setStoragePath(reference);
        recording.setStatus(RecordingStatus.COMPLETED);

        MeetingRecording saved = recordingRepository.save(recording);

        // Publish event to trigger the processing pipeline via Kafka
        String language = resolveLanguageFromMeeting(meeting);
        eventPublisher.publishEvent(new SpringRecordingCompletedEvent(
                this,
                saved.getId(),
                meetingId,
                user.getId(),
                saved.getStoragePath(),
                language
        ));

        return saved;
    }

    public List<MeetingRecording> listRecordings(Long meetingId, User user) {
        Meeting meeting = getMeeting(meetingId);
        verifyParticipantOrHost(meeting, user.getId());

        return recordingRepository.findByMeetingId(meetingId);
    }

    public Path getRecordingFile(Long meetingId, Long recordingId, User user) {
        Meeting meeting = getMeeting(meetingId);
        verifyParticipantOrHost(meeting, user.getId());

        MeetingRecording recording = recordingRepository.findById(recordingId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Recording not found"));

        if (!recording.getMeetingId().equals(meetingId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Recording does not belong to this meeting");
        }

        // Playback only needs the bytes. Tying it to COMPLETED made the audio unplayable while
        // transcription was still running and permanently unavailable if transcription failed.
        if (recording.getStoragePath() == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Recording file is not available");
        }

        try {
            return recordingStorage.localCopy(recording.getStoragePath());
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Recording file is not available");
        }
    }

    /**
     * Closes any orphaned STARTED recordings when a meeting ends so they do not
     * remain stuck in STARTED state or trigger 404/409 errors later.
     */
    @EventListener
    public void onMeetingEnded(SpringMeetingEndedEvent event) {
        if (event == null || event.getMeetingId() == null) {
            return;
        }
        recordingRepository.findByMeetingIdAndStatus(event.getMeetingId(), RecordingStatus.STARTED)
                .ifPresent(recording -> {
                    log.info("Closing orphaned STARTED recording {} for ended meeting {}",
                            recording.getId(), event.getMeetingId());
                    recording.setEndedAt(LocalDateTime.now());
                    if (recording.getStartedAt() != null) {
                        recording.setDuration(Duration.between(recording.getStartedAt(), recording.getEndedAt()).toSeconds());
                    }
                    recording.setStatus(RecordingStatus.FAILED);
                    recordingRepository.save(recording);
                });
    }

    private Meeting getMeeting(Long meetingId) {
        return meetingRepository.findById(meetingId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Meeting not found"));
    }

    private void verifyHost(Meeting meeting, Long userId) {
        log.info("verifyHost: meetingId = {}, hostId = {}, userId = {}", meeting.getId(), meeting.getHost().getId(), userId);
        if (!meeting.getHost().getId().equals(userId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the meeting host can perform this action. Host: " + meeting.getHost().getId() + ", User: " + userId);
        }
    }

    private void verifyParticipantOrHost(Meeting meeting, Long userId) {
        boolean isHost = meeting.getHost().getId().equals(userId);
        boolean isParticipant = participantRepository.existsByMeetingIdAndUserId(meeting.getId(), userId);
        if (!isHost && !isParticipant) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "You are not authorized to access this meeting");
        }
    }

    private String getFileExtension(String filename) {
        if (filename == null || filename.lastIndexOf('.') == -1) {
            return "mp4";
        }
        String raw = filename.substring(filename.lastIndexOf('.') + 1);
        // Only keep a short alphanumeric suffix: the client-supplied name must never
        // contribute separators or traversal sequences to the stored path.
        String safe = raw.replaceAll("[^A-Za-z0-9]", "");
        if (safe.isBlank() || safe.length() > 10) {
            return "mp4";
        }
        return safe.toLowerCase();
    }

    /**
     * Resolves the language for transcription from the meeting.
     * Currently defaults to "en". In a future phase this could read
     * a language field on the Meeting entity if added.
     */
    private String resolveLanguageFromMeeting(Meeting meeting) {
        return "en";
    }
}
