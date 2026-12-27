package com.meetmind.meetmind_backend.translation;

import com.meetmind.meetmind_backend.ai.GeminiService;
import com.meetmind.meetmind_backend.event.SpringLiveSpeechTranscribedEvent;
import com.meetmind.meetmind_backend.user.User;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/meetings/{meetingId}/translations")
public class TranslationController {

    private static final Logger log = LoggerFactory.getLogger(TranslationController.class);

    private final LiveTranslationService translationService;
    private final TranslationPreferenceService preferenceService;
    private final ApplicationEventPublisher eventPublisher;
    private final GeminiService geminiService;

    public TranslationController(
            LiveTranslationService translationService,
            TranslationPreferenceService preferenceService,
            ApplicationEventPublisher eventPublisher,
            GeminiService geminiService) {
        this.translationService = translationService;
        this.preferenceService = preferenceService;
        this.eventPublisher = eventPublisher;
        this.geminiService = geminiService;
    }

    /**
     * Lists translations for a meeting, optionally filtered by targetLanguage.
     * Accessible by participants and host.
     */
    @GetMapping
    public ResponseEntity<List<LiveTranslation>> listTranslations(
            @PathVariable Long meetingId,
            @RequestParam(required = false) String targetLanguage,
            @AuthenticationPrincipal User user) {
        if (user == null) {
            return ResponseEntity.status(401).build();
        }
        List<LiveTranslation> translations = translationService.getTranslations(meetingId, targetLanguage, user);
        return ResponseEntity.ok(translations);
    }

    /**
     * Sets user's preferred target language for this meeting.
     */
    @PostMapping("/preference")
    public ResponseEntity<Map<String, String>> setLanguagePreference(
            @PathVariable Long meetingId,
            @RequestBody Map<String, String> body,
            @AuthenticationPrincipal User user) {
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        translationService.verifyAccess(meetingId, user.getId());
        Long userId = user.getId();
        String targetLanguage = body.getOrDefault("targetLanguage", "en");
        preferenceService.setUserLanguagePreference(meetingId, userId, targetLanguage);
        return ResponseEntity.ok(Map.of(
                "meetingId", String.valueOf(meetingId),
                "userId", String.valueOf(userId),
                "targetLanguage", targetLanguage,
                "status", "UPDATED"));
    }

    /**
     * Triggers live translation for a text chunk and broadcasts to the relevant
     * STOMP topic.
     */
    @PostMapping(value = "/live", produces = "application/json;charset=UTF-8")
    public ResponseEntity<List<LiveTranslation>> translateLive(
            @PathVariable Long meetingId,
            @RequestBody LiveTranslateRequest request,
            @AuthenticationPrincipal User user) throws TranslationException {

        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        // Prevent injecting speech into meetings the caller does not belong to.
        translationService.verifyAccess(meetingId, user.getId());

        String speaker = request.getSpeaker() != null ? request.getSpeaker()
                : (user != null ? user.getName() : "Speaker");
        List<LiveTranslation> responseList;
        if (request.getTargetLanguage() != null && !request.getTargetLanguage().isBlank()) {
            LiveTranslation result = translationService.translateAndBroadcast(
                    meetingId,
                    request.getSegmentId(),
                    request.getSourceText(),
                    request.getSourceLanguage(),
                    request.getTargetLanguage(),
                    speaker,
                    request.getTimestamp());
            responseList = result != null ? List.of(result) : List.of();
        } else {
            responseList = translationService.processLiveTranscriptSegment(
                    meetingId,
                    request.getSegmentId(),
                    request.getSourceText(),
                    request.getSourceLanguage(),
                    request.getTargetLanguage(),
                    speaker,
                    request.getTimestamp());
        }
        if (request.getSourceText() != null && !request.getSourceText().isBlank()) {
            eventPublisher.publishEvent(new SpringLiveSpeechTranscribedEvent(
                    this,
                    meetingId,
                    user.getId(),
                    speaker,
                    request.getSourceText()));
        }
        return ResponseEntity.ok(responseList);
    }

    /**
     * Accepts a short live audio clip (WAV/M4A) from an active call client,
     * transcribes
     * it via Gemini inline audio, persists the transcript segment, translates for
     * all active
     * target languages, and broadcasts subtitles over STOMP.
     */
    @PostMapping(value = "/live-audio", consumes = MediaType.MULTIPART_FORM_DATA_VALUE, produces = "application/json;charset=UTF-8")
    public ResponseEntity<List<LiveTranslation>> translateLiveAudio(
            @PathVariable Long meetingId,
            @RequestParam("audio") MultipartFile audio,
            @RequestParam(value = "sourceLanguage", defaultValue = "en") String sourceLanguage,
            @RequestParam(value = "targetLanguage", required = false) String targetLanguage,
            @RequestParam(value = "speaker", required = false) String speaker,
            @RequestParam(value = "timestamp", required = false) Long timestamp,
            @AuthenticationPrincipal User user) {
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        translationService.verifyAccess(meetingId, user.getId());
        if (audio == null || audio.isEmpty()) {
            return ResponseEntity.ok(List.of());
        }

        String resolvedSpeaker = (speaker != null && !speaker.isBlank()) ? speaker : user.getName();
        String mimeType = audio.getContentType() != null ? audio.getContentType() : "audio/wav";
        try {
            String transcribedText = geminiService.transcribeShortAudioBytes(
                    audio.getBytes(), mimeType, sourceLanguage);
            if (transcribedText == null || transcribedText.isBlank()) {
                return ResponseEntity.ok(List.of());
            }

            log.info("TranslationController: Live audio transcribed ({} -> {}): '{}'",
                    resolvedSpeaker, sourceLanguage, transcribedText);
            if (targetLanguage != null && !targetLanguage.isBlank()) {
                preferenceService.setUserLanguagePreference(meetingId, user.getId(), targetLanguage);
            }
            List<LiveTranslation> results = translationService.processLiveTranscriptSegment(
                    meetingId,
                    null,
                    transcribedText,
                    sourceLanguage,
                    targetLanguage,
                    resolvedSpeaker,
                    timestamp != null ? timestamp : System.currentTimeMillis());
            eventPublisher.publishEvent(new SpringLiveSpeechTranscribedEvent(
                    this,
                    meetingId,
                    user.getId(),
                    resolvedSpeaker,
                    transcribedText));
            return ResponseEntity.ok(results);
        } catch (Exception e) {
            log.warn("TranslationController: Live audio processing failed for meeting {}: {}",
                    meetingId, e.getMessage());
            return ResponseEntity.ok(List.of());
        }
    }

    public static class LiveTranslateRequest {
        private Long segmentId;
        private String sourceText;
        private String sourceLanguage;
        private String targetLanguage;
        private String speaker;
        private Long timestamp;

        public LiveTranslateRequest() {
        }

        public Long getSegmentId() {
            return segmentId;
        }

        public void setSegmentId(Long segmentId) {
            this.segmentId = segmentId;
        }

        public String getSourceText() {
            return sourceText;
        }

        public void setSourceText(String sourceText) {
            this.sourceText = sourceText;
        }

        public String getSourceLanguage() {
            return sourceLanguage;
        }

        public void setSourceLanguage(String sourceLanguage) {
            this.sourceLanguage = sourceLanguage;
        }

        public String getTargetLanguage() {
            return targetLanguage;
        }

        public void setTargetLanguage(String targetLanguage) {
            this.targetLanguage = targetLanguage;
        }

        public String getSpeaker() {
            return speaker;
        }

        public void setSpeaker(String speaker) {
            this.speaker = speaker;
        }

        public Long getTimestamp() {
            return timestamp;
        }

        public void setTimestamp(Long timestamp) {
            this.timestamp = timestamp;
        }
    }
}
