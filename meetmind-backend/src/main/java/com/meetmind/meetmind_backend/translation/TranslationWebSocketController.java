package com.meetmind.meetmind_backend.translation;

import com.meetmind.meetmind_backend.event.SpringLiveSpeechTranscribedEvent;
import com.meetmind.meetmind_backend.user.User;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.stereotype.Controller;

import java.security.Principal;

@Controller
public class TranslationWebSocketController {

    private static final Logger log = LoggerFactory.getLogger(TranslationWebSocketController.class);

    private final LiveTranslationService translationService;
    private final TranslationPreferenceService preferenceService;
    private final ApplicationEventPublisher eventPublisher;

    public TranslationWebSocketController(
            LiveTranslationService translationService,
            TranslationPreferenceService preferenceService,
            ApplicationEventPublisher eventPublisher
    ) {
        this.translationService = translationService;
        this.preferenceService = preferenceService;
        this.eventPublisher = eventPublisher;
    }

    /**
     * Endpoint for live speech / transcript translation requests over WebSocket.
     * Destination: /app/meetings/{meetingId}/translate
     */
    @MessageMapping("/meetings/{meetingId}/translate")
    public void handleLiveTranslate(
            @DestinationVariable Long meetingId,
            @Payload LiveTranslateMessage message,
            Principal principal
    ) {
        User currentUser = extractUser(principal);
        String speaker = message.speaker();
        if (speaker == null && currentUser != null) {
            speaker = currentUser.getName();
        }

        try {
            if (message.targetLanguage() != null && !message.targetLanguage().isBlank()) {
                Long uid = currentUser != null ? currentUser.getId() : (long) Math.abs(speaker != null ? speaker.hashCode() : 1);
                preferenceService.setUserLanguagePreference(meetingId, uid, message.targetLanguage());
            }

            // Always process across all active target languages in the meeting so all participants receive translations
            translationService.processLiveTranscriptSegment(
                    meetingId,
                    message.segmentId(),
                    message.sourceText(),
                    message.sourceLanguage(),
                    speaker,
                    message.timestamp()
            );

            // Also guarantee that the speaker's requested targetLanguage is translated and broadcasted
            if (message.targetLanguage() != null && !message.targetLanguage().isBlank()) {
                translationService.translateAndBroadcast(
                        meetingId,
                        message.segmentId(),
                        message.sourceText(),
                        message.sourceLanguage(),
                        message.targetLanguage(),
                        speaker,
                        message.timestamp()
                );
            }

            // Bridge verbal speech recognition into AI Proxy answering system
            if (message.sourceText() != null && !message.sourceText().isBlank()) {
                Long userId = currentUser != null ? currentUser.getId() : null;
                eventPublisher.publishEvent(new SpringLiveSpeechTranscribedEvent(
                        this,
                        meetingId,
                        userId,
                        speaker,
                        message.sourceText()
                ));
            }
        } catch (Exception e) {
            log.error("TranslationWebSocketController: Error translating message in meeting {}: {}",
                    meetingId, e.getMessage());
        }
    }

    /**
     * Endpoint for a user to register or change their preferred translation target language.
     * Destination: /app/meetings/{meetingId}/language-preference
     */
    @MessageMapping("/meetings/{meetingId}/language-preference")
    public void handleLanguagePreference(
            @DestinationVariable Long meetingId,
            @Payload LanguagePreferenceMessage message,
            Principal principal
    ) {
        User currentUser = extractUser(principal);
        if (currentUser != null && message.targetLanguage() != null && !message.targetLanguage().isBlank()) {
            preferenceService.setUserLanguagePreference(meetingId, currentUser.getId(), message.targetLanguage());
            log.info("TranslationWebSocketController: Set language preference '{}' for user {} in meeting {}",
                    message.targetLanguage(), currentUser.getId(), meetingId);
        }
    }

    private User extractUser(Principal principal) {
        if (principal instanceof UsernamePasswordAuthenticationToken auth) {
            if (auth.getPrincipal() instanceof com.meetmind.meetmind_backend.auth.UserPrincipal up) {
                return up.getUser();
            }
            if (auth.getPrincipal() instanceof User user) {
                return user;
            }
        }
        if (principal instanceof com.meetmind.meetmind_backend.auth.UserPrincipal up) {
            return up.getUser();
        }
        return null;
    }

    public record LiveTranslateMessage(
            Long segmentId,
            String sourceText,
            String sourceLanguage,
            String targetLanguage,
            String speaker,
            Long timestamp
    ) {}

    public record LanguagePreferenceMessage(
            String targetLanguage
    ) {}
}
