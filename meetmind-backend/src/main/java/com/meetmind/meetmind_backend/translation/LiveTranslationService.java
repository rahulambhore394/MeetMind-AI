package com.meetmind.meetmind_backend.translation;

import com.meetmind.meetmind_backend.meeting.MeetingRepository;
import com.meetmind.meetmind_backend.participant.ParticipantRepository;
import com.meetmind.meetmind_backend.transcription.MeetingTranscript;
import com.meetmind.meetmind_backend.transcription.TranscriptRepository;
import com.meetmind.meetmind_backend.transcription.TranscriptSegment;
import com.meetmind.meetmind_backend.transcription.TranscriptSegmentRepository;
import com.meetmind.meetmind_backend.transcription.TranscriptionStatus;
import com.meetmind.meetmind_backend.user.User;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class LiveTranslationService {

    private static final Logger log = LoggerFactory.getLogger(LiveTranslationService.class);

    private final TranslationProvider provider;
    private final LiveTranslationRepository translationRepository;
    private final TranslationPreferenceService preferenceService;
    private final SimpMessagingTemplate messagingTemplate;
    private final MeetingRepository meetingRepository;
    private final ParticipantRepository participantRepository;
    private final TranscriptRepository transcriptRepository;
    private final TranscriptSegmentRepository segmentRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.meetmind.meetmind_backend.representative.AiProxySpeechService aiProxySpeechService;

    public LiveTranslationService(
            TranslationProvider provider,
            LiveTranslationRepository translationRepository,
            TranslationPreferenceService preferenceService,
            SimpMessagingTemplate messagingTemplate,
            MeetingRepository meetingRepository,
            ParticipantRepository participantRepository,
            TranscriptRepository transcriptRepository,
            TranscriptSegmentRepository segmentRepository) {
        this.provider = provider;
        this.translationRepository = translationRepository;
        this.preferenceService = preferenceService;
        this.messagingTemplate = messagingTemplate;
        this.meetingRepository = meetingRepository;
        this.participantRepository = participantRepository;
        this.transcriptRepository = transcriptRepository;
        this.segmentRepository = segmentRepository;
    }

    /**
     * Translates a single text segment into a specific target language, persists
     * it,
     * and broadcasts it to the corresponding language-specific STOMP topic.
     */
    @Transactional
    public LiveTranslation translateAndBroadcast(
            Long meetingId,
            Long segmentId,
            String sourceText,
            String sourceLanguage,
            String targetLanguage,
            String speaker,
            Long timestamp) throws TranslationException {

        if (meetingId == null) {
            throw new TranslationException("Meeting ID cannot be null");
        }
        if (sourceText == null || sourceText.isBlank()) {
            throw new TranslationException("Source text cannot be null or blank");
        }

        String srcLang = sourceLanguage != null ? sourceLanguage.trim().toLowerCase() : "en";
        String tgtLang = targetLanguage != null ? targetLanguage.trim().toLowerCase() : "en";

        if (segmentId == null && !sourceText.isBlank()) {
            try {
                segmentId = recordLiveSpeechSegment(meetingId, sourceText, srcLang, speaker, timestamp);
            } catch (Exception e) {
                log.warn("LiveTranslationService: Failed to record transcript segment: {}", e.getMessage());
            }
        }

        // Idempotency: Skip if already translated for this segment & target language
        if (segmentId != null
                && translationRepository.existsByTranscriptSegmentIdAndTargetLanguage(segmentId, tgtLang)) {
            log.info("LiveTranslationService: Duplicate translation for segment {} and lang {}. Skipping.",
                    segmentId, tgtLang);
            List<LiveTranslation> existing = translationRepository.findByTranscriptSegmentId(segmentId);
            return existing.stream()
                    .filter(t -> t.getTargetLanguage().equalsIgnoreCase(tgtLang))
                    .findFirst()
                    .orElse(null);
        }

        TranslationResult result;
        if (srcLang.equalsIgnoreCase(tgtLang)) {
            result = new TranslationResult(sourceText, sourceText, srcLang, tgtLang, provider.providerName());
        } else {
            result = provider.translate(sourceText, srcLang, tgtLang);
        }

        LiveTranslation entity = new LiveTranslation();
        entity.setMeetingId(meetingId);
        entity.setTranscriptSegmentId(segmentId);
        entity.setSourceLanguage(srcLang);
        entity.setTargetLanguage(tgtLang);
        entity.setSourceText(sourceText);
        String safeTranslatedText = (result != null && result.getTranslatedText() != null)
                ? result.getTranslatedText()
                : sourceText;
        entity.setTranslatedText(safeTranslatedText);
        entity.setSpeaker(speaker);
        entity.setTimestamp(timestamp != null ? timestamp : System.currentTimeMillis());
        entity.setProviderName(result != null ? result.getProvider() : provider.providerName());

        LiveTranslation saved = translationRepository.save(entity);

        // Real-time delivery: broadcast ONLY to the target language topic
        String destination = "/topic/meetings/" + meetingId + "/translations/" + tgtLang;
        LiveTranslationDto dto = new LiveTranslationDto(
                saved.getId(),
                saved.getMeetingId(),
                saved.getTranscriptSegmentId(),
                saved.getSourceLanguage(),
                saved.getTargetLanguage(),
                saved.getSourceText(),
                saved.getTranslatedText(),
                saved.getSpeaker(),
                saved.getTimestamp());

        try {
            messagingTemplate.convertAndSend(destination, dto);
            log.debug("LiveTranslationService: Broadcasted translation {} to {}", saved.getId(), destination);
        } catch (Exception e) {
            log.warn("LiveTranslationService: Failed to broadcast to WebSocket {}: {}", destination, e.getMessage());
        }

        return saved;
    }

    /**
     * Translates a live transcript segment to all active requested target languages
     * in the meeting.
     */
    @Transactional
    public List<LiveTranslation> processLiveTranscriptSegment(
            Long meetingId,
            Long segmentId,
            String sourceText,
            String sourceLanguage,
            String requestedTargetLanguage,
            String speaker,
            Long timestamp) {
        if (segmentId == null && sourceText != null && !sourceText.isBlank()) {
            try {
                String srcLang = sourceLanguage != null ? sourceLanguage.trim().toLowerCase() : "en";
                segmentId = recordLiveSpeechSegment(meetingId, sourceText, srcLang, speaker, timestamp);
            } catch (Exception e) {
                log.warn("LiveTranslationService: Failed to record transcript segment in process: {}", e.getMessage());
            }
        }

        Set<String> activeTargetLanguages = new HashSet<>();
        Set<String> registeredPrefs = preferenceService.getActiveTargetLanguages(meetingId);
        if (registeredPrefs != null) {
            activeTargetLanguages.addAll(registeredPrefs);
        }
        // Always include default English so non-regional or default listeners receive
        // translations
        activeTargetLanguages.add("en");
        // Ensure the explicitly requested target language is honoured even if the
        // preference store (Redis) is unavailable.
        if (requestedTargetLanguage != null && !requestedTargetLanguage.isBlank()) {
            activeTargetLanguages.add(requestedTargetLanguage.trim().toLowerCase());
        }

        List<LiveTranslation> results = new ArrayList<>();
        for (String targetLang : activeTargetLanguages) {
            try {
                LiveTranslation translation = translateAndBroadcast(
                        meetingId,
                        segmentId,
                        sourceText,
                        sourceLanguage,
                        targetLang,
                        speaker,
                        timestamp);
                if (translation != null) {
                    results.add(translation);
                }
            } catch (TranslationException e) {
                log.error("LiveTranslationService: Failed translating segment {} to {}: {}",
                        segmentId, targetLang, e.getMessage());
            }
        }
        return results;
    }

    private synchronized Long recordLiveSpeechSegment(
            Long meetingId,
            String sourceText,
            String sourceLanguage,
            String speaker,
            Long timestamp) {
        if (meetingId == null || sourceText == null || sourceText.isBlank())
            return null;

        MeetingTranscript transcript = transcriptRepository.findByMeetingId(meetingId).stream()
                .filter(t -> t.getStatus() == TranscriptionStatus.PROCESSING
                        || t.getStatus() == TranscriptionStatus.PENDING
                        || t.getStatus() == TranscriptionStatus.COMPLETED)
                .findFirst()
                .orElseGet(() -> {
                    MeetingTranscript t = new MeetingTranscript();
                    t.setMeetingId(meetingId);
                    t.setLanguage(sourceLanguage != null ? sourceLanguage.trim().toLowerCase() : "en");
                    t.setStatus(TranscriptionStatus.PROCESSING);
                    t.setProviderName("live-speech-stt");
                    return transcriptRepository.save(t);
                });

        List<TranscriptSegment> existing = segmentRepository.findByTranscriptIdOrderBySegmentIndex(transcript.getId());
        int nextIndex = existing.size();

        TranscriptSegment segment = new TranscriptSegment();
        segment.setTranscriptId(transcript.getId());
        segment.setSegmentIndex(nextIndex);
        segment.setText(sourceText.trim());
        segment.setSpeaker(speaker != null && !speaker.isBlank() ? speaker.trim() : "Speaker");
        // startMs/endMs must be OFFSETS from the start of the meeting, not wall-clock
        // epoch millis. Storing an epoch value corrupts chapter time ranges (e.g.
        // "29910370:54"). Compute a safe offset relative to the meeting/transcript start.
        long nowMs = (timestamp != null && timestamp > 0) ? timestamp : System.currentTimeMillis();
        java.time.LocalDateTime baseTime = null;
        var meetingOpt = meetingRepository.findById(meetingId);
        if (meetingOpt.isPresent() && meetingOpt.get().getStartedAt() != null) {
            baseTime = meetingOpt.get().getStartedAt();
        } else if (transcript.getCreatedAt() != null) {
            baseTime = transcript.getCreatedAt();
        }
        long start;
        if (baseTime != null) {
            long baseMs = baseTime.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
            start = Math.max(0L, nowMs - baseMs);
        } else {
            start = (long) nextIndex * 5000L;
        }
        segment.setStartMs(start);
        segment.setEndMs(start + 1500L);
        segment.setConfidence(0.95);
        segment = segmentRepository.save(segment);

        String full = transcript.getFullText();
        String updatedFull = (full == null || full.isBlank()) ? sourceText.trim()
                : full.trim() + " " + sourceText.trim();
        transcript.setFullText(updatedFull);
        transcriptRepository.save(transcript);

        if (messagingTemplate != null) {
            messagingTemplate.convertAndSend(
                    "/topic/meetings/" + meetingId + "/transcript",
                    Map.of(
                            "type", "TRANSCRIPT_SEGMENT_ADDED",
                            "segmentId", segment.getId(),
                            "transcriptId", transcript.getId(),
                            "speaker", segment.getSpeaker(),
                            "text", segment.getText(),
                            "startMs", segment.getStartMs(),
                            "endMs", segment.getEndMs(),
                            "timestamp", System.currentTimeMillis()));
        }

        if (aiProxySpeechService != null) {
            try {
                aiProxySpeechService.handleIncomingChatMessage(meetingId, null, segment.getSpeaker(), sourceText);
            } catch (Exception e) {
                log.warn("LiveTranslationService: Failed to trigger AI Proxy speech check for transcript: {}",
                        e.getMessage());
            }
        }

        return segment.getId();
    }

    /**
     * Retrieves persisted translations for a meeting.
     */
    public List<LiveTranslation> getTranslations(Long meetingId, String targetLanguage, User user) {
        verifyAccess(meetingId, user.getId());

        if (targetLanguage != null && !targetLanguage.isBlank()) {
            return translationRepository.findByMeetingIdAndTargetLanguageOrderByCreatedAtAsc(
                    meetingId, targetLanguage.trim().toLowerCase());
        }
        return translationRepository.findByMeetingIdOrderByCreatedAtAsc(meetingId);
    }

    public void verifyAccess(Long meetingId, Long userId) {
        boolean isMeetingPresent = meetingRepository.existsById(meetingId);
        if (!isMeetingPresent) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Meeting not found");
        }
        boolean isHost = meetingRepository.findById(meetingId)
                .map(m -> m.getHost().getId().equals(userId))
                .orElse(false);
        boolean isParticipant = participantRepository.existsByMeetingIdAndUserId(meetingId, userId);
        if (!isHost && !isParticipant) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied: user is not part of this meeting");
        }
    }

    /**
     * DTO payload for real-time WebSocket translation messages.
     */
    public record LiveTranslationDto(
            Long id,
            Long meetingId,
            Long transcriptSegmentId,
            String sourceLanguage,
            String targetLanguage,
            String sourceText,
            String translatedText,
            String speaker,
            Long timestamp) {
    }
}
