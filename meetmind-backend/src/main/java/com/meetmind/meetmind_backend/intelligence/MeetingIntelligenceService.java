package com.meetmind.meetmind_backend.intelligence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.meetmind.meetmind_backend.intelligence.dto.ComprehensiveMeetingReportDto;
import com.meetmind.meetmind_backend.intelligence.dto.MeetingReportSummaryDto;
import com.meetmind.meetmind_backend.meeting.Meeting;
import com.meetmind.meetmind_backend.meeting.MeetingRepository;
import com.meetmind.meetmind_backend.meeting.MeetingStatus;
import com.meetmind.meetmind_backend.participant.MeetingParticipant;
import com.meetmind.meetmind_backend.participant.ParticipantRepository;
import com.meetmind.meetmind_backend.representative.AiRepresentative;
import com.meetmind.meetmind_backend.representative.AiRepresentativeRepository;
import com.meetmind.meetmind_backend.representative.RepresentativeReport;
import com.meetmind.meetmind_backend.representative.RepresentativeReportRepository;
import com.meetmind.meetmind_backend.transcription.MeetingTranscript;
import com.meetmind.meetmind_backend.transcription.TranscriptRepository;
import com.meetmind.meetmind_backend.transcription.TranscriptSegment;
import com.meetmind.meetmind_backend.transcription.TranscriptSegmentRepository;
import com.meetmind.meetmind_backend.transcription.TranscriptionStatus;
import com.meetmind.meetmind_backend.user.User;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class MeetingIntelligenceService {

    private static final Logger log = LoggerFactory.getLogger(MeetingIntelligenceService.class);

    private final MeetingIntelligenceProvider provider;
    private final MeetingSummaryRepository summaryRepository;
    private final ActionItemRepository actionItemRepository;
    private final TranscriptRepository transcriptRepository;
    private final TranscriptSegmentRepository segmentRepository;
    private final MeetingRepository meetingRepository;
    private final ParticipantRepository participantRepository;
    private final AiRepresentativeRepository aiRepresentativeRepository;
    private final RepresentativeReportRepository representativeReportRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectMapper objectMapper;
    private final com.meetmind.meetmind_backend.ai.GeminiService geminiService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.messaging.simp.SimpMessagingTemplate messagingTemplate;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.meetmind.meetmind_backend.translation.LiveTranslationRepository translationRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.meetmind.meetmind_backend.chat.ChatMessageRepository chatMessageRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.meetmind.meetmind_backend.user.UserRepository userRepository;

    private String resolveSenderName(Long senderId) {
        if (senderId == null) return "Participant";
        if (userRepository != null) {
            return userRepository.findById(senderId).map(User::getName).orElse("Participant " + senderId);
        }
        return "Participant " + senderId;
    }

    public MeetingIntelligenceService(
            MeetingIntelligenceProvider provider,
            MeetingSummaryRepository summaryRepository,
            ActionItemRepository actionItemRepository,
            TranscriptRepository transcriptRepository,
            TranscriptSegmentRepository segmentRepository,
            MeetingRepository meetingRepository,
            ParticipantRepository participantRepository,
            AiRepresentativeRepository aiRepresentativeRepository,
            RepresentativeReportRepository representativeReportRepository,
            ApplicationEventPublisher eventPublisher,
            ObjectMapper objectMapper,
            com.meetmind.meetmind_backend.ai.GeminiService geminiService
    ) {
        this.provider = provider;
        this.summaryRepository = summaryRepository;
        this.actionItemRepository = actionItemRepository;
        this.transcriptRepository = transcriptRepository;
        this.segmentRepository = segmentRepository;
        this.meetingRepository = meetingRepository;
        this.participantRepository = participantRepository;
        this.aiRepresentativeRepository = aiRepresentativeRepository;
        this.representativeReportRepository = representativeReportRepository;
        this.eventPublisher = eventPublisher;
        this.objectMapper = objectMapper;
        this.geminiService = geminiService;
    }

    @Transactional
    public MeetingSummary generateIntelligence(Long transcriptId) throws IntelligenceException {
        MeetingTranscript transcript = transcriptRepository.findById(transcriptId)
                .orElseThrow(() -> new IllegalArgumentException("Transcript not found: " + transcriptId));

        if (transcript.getStatus() != TranscriptionStatus.COMPLETED) {
            log.info("MeetingIntelligenceService: Finalizing transcript {} from status {} to COMPLETED", transcriptId, transcript.getStatus());
            transcript.setStatus(TranscriptionStatus.COMPLETED);
            transcript = transcriptRepository.save(transcript);
        }

        Long meetingId = transcript.getMeetingId();
        log.info("MeetingIntelligenceService: Generating intelligence for transcript {} (meeting {})", transcriptId, meetingId);

        MeetingSummary summary = summaryRepository.findByTranscriptId(transcriptId)
                .orElseGet(() -> {
                    MeetingSummary s = new MeetingSummary();
                    s.setMeetingId(meetingId);
                    s.setTranscriptId(transcriptId);
                    return s;
                });
        
        summary.setStatus("PROCESSING");
        summary = summaryRepository.save(summary);

        try {
            List<TranscriptSegment> segments = segmentRepository.findByTranscriptIdOrderBySegmentIndex(transcriptId);
            String fullText = transcript.getFullText() != null ? transcript.getFullText() : "";

            if (fullText.isBlank() && segments.isEmpty()) {
                summary.setSummary("No transcript content provided");
                summary.setKeyPointsJson("[]");
                summary.setDecisionsJson("[]");
                summary.setTopicsJson("[]");
                summary.setQuestionsJson("[]");
                summary.setStatus("COMPLETED");
                return summaryRepository.save(summary);
            }

            IntelligenceResult result = provider.analyze(fullText, segments, transcript.getLanguage());

            summary.setSummary(result.summary());
            summary.setKeyPointsJson(toJson(result.keyPoints()));
            summary.setDecisionsJson(toJson(result.decisions()));
            summary.setTopicsJson(toJson(result.topics()));
            summary.setQuestionsJson(toJson(result.questions()));
            summary.setAnalysisJson(toJson(result.analysisMetrics()));
            summary.setProviderName(result.providerName());
            summary.setModelMetadata(result.modelMetadata());
            summary.setStatus("COMPLETED");

            summary = summaryRepository.save(summary);

            actionItemRepository.deleteByMeetingSummaryId(summary.getId());

            List<ActionItem> savedItems = new ArrayList<>();
            if (result.actionItems() != null) {
                for (ActionItemData data : result.actionItems()) {
                    ActionItem item = new ActionItem();
                    item.setMeetingId(meetingId);
                    item.setMeetingSummaryId(summary.getId());
                    item.setDescription(data.description());
                    item.setAssignedUser(data.assignedUser());
                    item.setDueDate(data.dueDate());
                    item.setConfidence(data.confidence() != null ? data.confidence() : 0.5);
                    item.setStatus(ActionItemStatus.PENDING);
                    item = actionItemRepository.save(item);
                    savedItems.add(item);

                    if (item.getAssignedUser() != null && !item.getAssignedUser().isBlank()) {
                        eventPublisher.publishEvent(new SpringActionItemAssignedEvent(
                            this, item.getId(), meetingId, item.getAssignedUser(), item.getDescription()
                        ));
                    }
                }
            }

            log.info("MeetingIntelligenceService: Persisted intelligence summary {} for meeting {} with {} action items",
                    summary.getId(), meetingId, savedItems.size());

            if (messagingTemplate != null) {
                messagingTemplate.convertAndSend(
                        "/topic/meetings/" + meetingId + "/action-items",
                        Map.of(
                                "type", "ACTION_ITEMS_EXTRACTED",
                                "meetingId", meetingId,
                                "count", savedItems.size(),
                                "timestamp", System.currentTimeMillis()
                        )
                );
                messagingTemplate.convertAndSend(
                        "/topic/meetings/" + meetingId + "/decisions",
                        Map.of(
                                "type", "DECISIONS_UPDATED",
                                "meetingId", meetingId,
                                "decisions", result.decisions(),
                                "timestamp", System.currentTimeMillis()
                        )
                );
                messagingTemplate.convertAndSend(
                        "/topic/meetings/" + meetingId + "/intelligence",
                        Map.of(
                                "type", "AI_SUMMARY_READY",
                                "meetingId", meetingId,
                                "summaryId", summary.getId(),
                                "actionItemCount", savedItems.size(),
                                "timestamp", System.currentTimeMillis()
                        )
                );
            }

            eventPublisher.publishEvent(new SpringAiSummaryReadyEvent(
                    this,
                    summary.getId(),
                    meetingId,
                    transcriptId,
                    savedItems.size(),
                    true
            ));

            return summary;
        } catch (Exception e) {
            log.error("MeetingIntelligenceService: Intelligence generation failed for transcript {}", transcriptId, e);
            summary.setStatus("FAILED");
            summaryRepository.save(summary);
            throw (e instanceof IntelligenceException) ? (IntelligenceException) e : new IntelligenceException(e.getMessage(), e);
        }
    }

    @Transactional
    public MeetingSummary autoGenerateSummaryOnMeetingEnd(Long meetingId) {
        log.info("MeetingIntelligenceService: Generating meeting summary on conclusion for meeting {}", meetingId);
        return generateOrUpdateMeetingIntelligence(meetingId, true);
    }

    @Transactional
    public MeetingSummary generateOrUpdateMeetingIntelligence(Long meetingId, boolean forceRefresh) {
        Meeting meeting = meetingRepository.findById(meetingId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Meeting not found"));

        Optional<MeetingSummary> existingOpt = summaryRepository.findByMeetingId(meetingId);
        if (!forceRefresh && existingOpt.isPresent() && "COMPLETED".equalsIgnoreCase(existingOpt.get().getStatus())) {
            return existingOpt.get();
        }

        List<MeetingTranscript> existingTranscripts = transcriptRepository.findByMeetingId(meetingId);
        MeetingTranscript transcript = !existingTranscripts.isEmpty() ? existingTranscripts.get(0) : null;

        // Step 1: Check if live translations were recorded and reconstruct transcript/segments if needed
        if (translationRepository != null) {
            List<com.meetmind.meetmind_backend.translation.LiveTranslation> liveTranslations =
                    translationRepository.findByMeetingIdOrderByCreatedAtAsc(meetingId);
            if (!liveTranslations.isEmpty()) {
                if (transcript == null) {
                    transcript = new MeetingTranscript();
                    transcript.setMeetingId(meetingId);
                    transcript.setStatus(TranscriptionStatus.COMPLETED);
                    transcript.setLanguage("en");
                    transcript.setProviderName("live-speech-stt");
                    transcript = transcriptRepository.save(transcript);
                }

                List<TranscriptSegment> existingSegments = segmentRepository.findByTranscriptIdOrderBySegmentIndex(transcript.getId());
                if (existingSegments.isEmpty()) {
                    List<String> collectedTexts = new ArrayList<>();
                    int segIdx = 0;
                    for (com.meetmind.meetmind_backend.translation.LiveTranslation lt : liveTranslations) {
                        String text = (lt.getSourceText() != null && !lt.getSourceText().isBlank())
                                ? lt.getSourceText().trim()
                                : (lt.getTranslatedText() != null ? lt.getTranslatedText().trim() : "");
                        if (!text.isBlank()) {
                            TranscriptSegment seg = new TranscriptSegment();
                            seg.setTranscriptId(transcript.getId());
                            seg.setSegmentIndex(segIdx++);
                            seg.setSpeaker(lt.getSpeaker() != null && !lt.getSpeaker().isBlank() ? lt.getSpeaker().trim() : "Participant");
                            seg.setText(text);
                            long ts = (lt.getTimestamp() != null && lt.getTimestamp() > 0) ? lt.getTimestamp() : System.currentTimeMillis();
                            seg.setStartMs(ts);
                            seg.setEndMs(ts + 2000L);
                            seg.setConfidence(0.95);
                            segmentRepository.save(seg);
                            collectedTexts.add(text);
                        }
                    }
                    if (!collectedTexts.isEmpty()) {
                        transcript.setFullText(String.join(" ", collectedTexts));
                        transcript.setStatus(TranscriptionStatus.COMPLETED);
                        transcript = transcriptRepository.save(transcript);
                    }
                }
            }
        }

        // Step 1b: If transcript segments are still empty, check chat messages
        if ((transcript == null || segmentRepository.findByTranscriptIdOrderBySegmentIndex(transcript.getId()).isEmpty()) && chatMessageRepository != null) {
            try {
                var chatPage = chatMessageRepository.findByMeetingIdAndDeletedFalse(meetingId, org.springframework.data.domain.Pageable.unpaged());
                List<com.meetmind.meetmind_backend.chat.ChatMessage> chatMsgs = chatPage.getContent();
                if (!chatMsgs.isEmpty()) {
                    if (transcript == null) {
                        transcript = new MeetingTranscript();
                        transcript.setMeetingId(meetingId);
                        transcript.setStatus(TranscriptionStatus.COMPLETED);
                        transcript.setLanguage("en");
                        transcript.setProviderName("meeting-chat");
                        transcript = transcriptRepository.save(transcript);
                    }
                    int segIdx = 0;
                    List<String> chatTexts = new ArrayList<>();
                    for (com.meetmind.meetmind_backend.chat.ChatMessage msg : chatMsgs) {
                        if (msg.getMessage() != null && !msg.getMessage().isBlank()) {
                            TranscriptSegment seg = new TranscriptSegment();
                            seg.setTranscriptId(transcript.getId());
                            seg.setSegmentIndex(segIdx++);
                            seg.setSpeaker(resolveSenderName(msg.getSenderId()));
                            seg.setText(msg.getMessage().trim());
                            long ts = System.currentTimeMillis();
                            seg.setStartMs(ts);
                            seg.setEndMs(ts + 1000L);
                            seg.setConfidence(0.95);
                            segmentRepository.save(seg);
                            chatTexts.add(seg.getSpeaker() + ": " + seg.getText());
                        }
                    }
                    if (!chatTexts.isEmpty()) {
                        transcript.setFullText(String.join("\n", chatTexts));
                        transcript.setStatus(TranscriptionStatus.COMPLETED);
                        transcript = transcriptRepository.save(transcript);
                    }
                }
            } catch (Exception e) {
                log.warn("MeetingIntelligenceService: Failed to pull chat messages for meeting {}: {}", meetingId, e.getMessage());
            }
        }

        // Step 2: If transcript exists, run intelligence analysis
        if (transcript != null) {
            List<TranscriptSegment> segments = segmentRepository.findByTranscriptIdOrderBySegmentIndex(transcript.getId());
            String fullText = (transcript.getFullText() != null && !transcript.getFullText().isBlank())
                    ? transcript.getFullText()
                    : segments.stream().map(TranscriptSegment::getText).collect(Collectors.joining(" "));

            if (!fullText.isBlank()) {
                transcript.setFullText(fullText);
                transcript.setStatus(TranscriptionStatus.COMPLETED);
                transcript = transcriptRepository.save(transcript);

                try {
                    return generateIntelligence(transcript.getId());
                } catch (Exception e) {
                    log.warn("MeetingIntelligenceService: Failed to process real intelligence for transcript {}: {}", transcript.getId(), e.getMessage());
                }
            }
        }

        final Long transcriptId = (transcript != null) ? transcript.getId() : null;
        MeetingSummary summary = existingOpt.orElseGet(() -> {
            MeetingSummary s = new MeetingSummary();
            s.setMeetingId(meetingId);
            if (transcriptId != null) {
                s.setTranscriptId(transcriptId);
            }
            return s;
        });

        String agendaContext = (meeting.getDescription() != null && !meeting.getDescription().isBlank())
                ? meeting.getDescription().trim()
                : "Scheduled collaboration session";
        String hostName = (meeting.getHost() != null && meeting.getHost().getName() != null)
                ? meeting.getHost().getName()
                : "Host";

        boolean isLive = meeting.getStatus() == MeetingStatus.LIVE;
        if (isLive) {
            summary.setSummary("Live meeting '" + meeting.getTitle() + "' in progress. MeetMind AI Copilot is actively listening to speech and chat to synthesize real-time executive takeaways, decisions, and action items.");
            summary.setKeyPointsJson(toJson(List.of(
                    "Meeting: " + meeting.getTitle(),
                    "Status: Live in progress",
                    "Host: " + hostName,
                    "Agenda: " + agendaContext,
                    "Live AI Copilot active"
            )));
        } else {
            summary.setSummary("Meeting '" + meeting.getTitle() + "' hosted by " + hostName + " has concluded. Agenda: " + agendaContext + ".");
            summary.setKeyPointsJson(toJson(List.of(
                    "Meeting: " + meeting.getTitle(),
                    "Host: " + hostName,
                    "Agenda: " + agendaContext,
                    "Status: Concluded"
            )));
        }
        summary.setDecisionsJson("[]");
        summary.setTopicsJson(toJson(List.of(meeting.getTitle())));
        summary.setQuestionsJson("[]");
        summary.setStatus("COMPLETED");
        summary.setProviderName("MeetMind-Intelligence-Engine");
        summary.setModelMetadata("1.0-real-data");

        summary = summaryRepository.save(summary);
        actionItemRepository.deleteByMeetingSummaryId(summary.getId());

        log.info("MeetingIntelligenceService: Real meeting summary saved for meeting {}", meetingId);

        if (messagingTemplate != null) {
            messagingTemplate.convertAndSend(
                    "/topic/meetings/" + meetingId + "/intelligence",
                    Map.of(
                            "type", "AI_SUMMARY_READY",
                            "meetingId", meetingId,
                            "summaryId", summary.getId(),
                            "actionItemCount", 0,
                            "timestamp", System.currentTimeMillis()
                    )
            );
        }

        return summary;
    }

    public ComprehensiveMeetingReportDto getComprehensiveReport(Long meetingId, User user) {
        verifyAccess(meetingId, user.getId());

        Meeting meeting = meetingRepository.findById(meetingId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Meeting not found"));

        MeetingSummary summary = summaryRepository.findByMeetingId(meetingId)
                .orElseGet(() -> autoGenerateSummaryOnMeetingEnd(meetingId));

        List<ActionItem> allActionItems = actionItemRepository.findByMeetingId(meetingId);

        // Filter user-specific tasks (matching name or email)
        String userName = user.getName();
        String userEmail = user.getEmail();

        List<ActionItem> myTasks = allActionItems.stream()
                .filter(item -> {
                    if (item.getAssignedUser() == null) return false;
                    String assigned = item.getAssignedUser().trim().toLowerCase();
                    return assigned.contains(userName.toLowerCase()) || assigned.contains(userEmail.toLowerCase());
                })
                .toList();

        // Group tasks per assigned user
        Map<String, List<ActionItem>> userTaskBreakdown = new LinkedHashMap<>();
        for (ActionItem item : allActionItems) {
            String assignee = (item.getAssignedUser() != null && !item.getAssignedUser().isBlank())
                    ? item.getAssignedUser().trim()
                    : "Unassigned";
            userTaskBreakdown.computeIfAbsent(assignee, k -> new ArrayList<>()).add(item);
        }

        // Check if AI Representative attended
        List<AiRepresentative> aiReps = aiRepresentativeRepository.findByMeetingId(meetingId);
        boolean hasAiRep = !aiReps.isEmpty();
        String meetingType = hasAiRep ? "AI_REPRESENTATIVE" : "NORMAL";

        ComprehensiveMeetingReportDto dto = new ComprehensiveMeetingReportDto();
        dto.setMeetingId(meetingId);
        dto.setTitle(meeting.getTitle());
        dto.setDescription(meeting.getDescription());
        dto.setMeetingCode(meeting.getMeetingCode() != null ? meeting.getMeetingCode() : "mm-" + meetingId);
        dto.setHostName(meeting.getHost() != null ? meeting.getHost().getName() : "Host");
        dto.setStartedAt(meeting.getStartedAt() != null ? meeting.getStartedAt().toString() : null);
        dto.setEndedAt(meeting.getEndedAt() != null ? meeting.getEndedAt().toString() : null);
        dto.setMeetingType(meetingType);
        dto.setStatus(meeting.getStatus().name());

        dto.setExecutiveSummary(summary.getSummary());
        dto.setKeyPoints(fromJsonList(summary.getKeyPointsJson()));
        dto.setDecisions(fromJsonList(summary.getDecisionsJson()));
        dto.setTopics(fromJsonList(summary.getTopicsJson()));
        dto.setQuestions(fromJsonList(summary.getQuestionsJson()));

        dto.setAllWorkAssignments(allActionItems);
        dto.setMyAssignedTasks(myTasks);
        dto.setUserTaskBreakdown(userTaskBreakdown);

        if (hasAiRep) {
            AiRepresentative firstRep = aiReps.get(0);
            dto.setRepresentativeId(firstRep.getId());

            representativeReportRepository.findByRepresentativeId(firstRep.getId()).ifPresent(repReport -> {
                dto.setOwnerRelevantQuestions(fromJsonList(repReport.getOwnerRelevantQuestionsJson()));
                dto.setMonitoredTopicsFound(fromJsonList(repReport.getMonitoredTopicsFoundJson()));
                dto.setAttendanceTimeline(fromJsonMap(repReport.getAttendanceTimelineJson()));
            });
        }

        return dto;
    }

    public List<MeetingReportSummaryDto> getAllMeetingReports(User user) {
        List<Meeting> meetings = meetingRepository.findAll();
        List<MeetingReportSummaryDto> reports = new ArrayList<>();

        String userName = user.getName();
        String userEmail = user.getEmail();

        for (Meeting m : meetings) {
            boolean isHost = m.getHost() != null && m.getHost().getId().equals(user.getId());
            boolean isParticipant = participantRepository.existsByMeetingIdAndUserId(m.getId(), user.getId());
            boolean isAiRepOwner = aiRepresentativeRepository.findByMeetingIdAndOwnerId(m.getId(), user.getId()).isPresent();

            if (isHost || isParticipant || isAiRepOwner) {
                MeetingSummary summary = summaryRepository.findByMeetingId(m.getId()).orElse(null);
                List<ActionItem> actionItems = actionItemRepository.findByMeetingId(m.getId());
                List<AiRepresentative> aiReps = aiRepresentativeRepository.findByMeetingId(m.getId());

                boolean hasAiRep = !aiReps.isEmpty();
                String meetingType = hasAiRep ? "AI_REPRESENTATIVE" : "NORMAL";

                int myTaskCount = (int) actionItems.stream()
                        .filter(item -> {
                            if (item.getAssignedUser() == null) return false;
                            String assigned = item.getAssignedUser().trim().toLowerCase();
                            return assigned.contains(userName.toLowerCase()) || assigned.contains(userEmail.toLowerCase());
                        })
                        .count();

                MeetingReportSummaryDto dto = new MeetingReportSummaryDto();
                dto.setMeetingId(m.getId());
                dto.setTitle(m.getTitle());
                dto.setDescription(m.getDescription());
                dto.setMeetingCode(m.getMeetingCode() != null ? m.getMeetingCode() : "mm-" + m.getId());
                dto.setHostName(m.getHost() != null ? m.getHost().getName() : "Host");
                dto.setStartedAt(m.getStartedAt() != null ? m.getStartedAt().toString() : null);
                dto.setEndedAt(m.getEndedAt() != null ? m.getEndedAt().toString() : null);
                dto.setMeetingType(meetingType);
                dto.setStatus(m.getStatus().name());
                dto.setSummarySnippet(summary != null ? summary.getSummary() : "No summary recorded yet.");
                dto.setActionItemCount(actionItems.size());
                dto.setMyTaskCount(myTaskCount);
                dto.setHasAiRepresentative(hasAiRep);

                reports.add(dto);
            }
        }

        // Sort latest meetings first
        reports.sort((a, b) -> Long.compare(b.getMeetingId(), a.getMeetingId()));
        return reports;
    }

    public SummaryDetailView getSummaryDetail(Long meetingId, User user) {
        verifyAccess(meetingId, user.getId());

        Meeting meeting = meetingRepository.findById(meetingId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Meeting not found"));

        MeetingSummary summary = summaryRepository.findByMeetingId(meetingId).orElse(null);

        boolean isLive = meeting.getStatus() == MeetingStatus.LIVE;
        boolean isPlaceholder = summary != null && (
                summary.getSummary() == null ||
                summary.getSummary().contains("actively listening") ||
                summary.getSummary().contains("will populate") ||
                summary.getSummary().contains("records will populate")
        );

        if (summary == null || (isLive && isPlaceholder) || (isPlaceholder && meeting.getStatus() == MeetingStatus.ENDED)) {
            try {
                summary = autoGenerateSummaryOnMeetingEnd(meetingId);
            } catch (Exception e) {
                log.warn("Auto-generate summary on demand failed for meeting {}: {}", meetingId, e.getMessage());
                if (summary == null) {
                    throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Intelligence summary not found for meeting: " + meetingId);
                }
            }
        }

        List<ActionItem> actionItems = actionItemRepository.findByMeetingSummaryId(summary.getId());
        Map<String, Object> metrics = fromJsonMap(summary.getAnalysisJson());
        List<TopicChapter> chapters = extractChaptersFromSummary(summary);
        List<ParkingQuestion> parkingLotItems = extractParkingLotFromSummary(summary);

        return new SummaryDetailView(
                summary.getId(),
                summary.getMeetingId(),
                summary.getTranscriptId(),
                summary.getSummary(),
                fromJsonList(summary.getKeyPointsJson()),
                fromJsonList(summary.getDecisionsJson()),
                fromJsonList(summary.getTopicsJson()),
                fromJsonList(summary.getQuestionsJson()),
                metrics,
                actionItems,
                summary.getStatus(),
                summary.getProviderName(),
                summary.getModelMetadata(),
                summary.getCreatedAt(),
                chapters,
                parkingLotItems
        );
    }

    public List<ActionItem> listActionItems(Long meetingId, User user) {
        verifyAccess(meetingId, user.getId());
        return actionItemRepository.findByMeetingId(meetingId);
    }

    @Transactional
    public ActionItem updateActionItemStatus(Long meetingId, Long actionItemId, ActionItemStatus status, User user) {
        verifyAccess(meetingId, user.getId());
        
        ActionItem item = actionItemRepository.findById(actionItemId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Action item not found"));
        
        if (!item.getMeetingId().equals(meetingId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Action item does not belong to this meeting");
        }
        
        item.setStatus(status);
        ActionItem saved = actionItemRepository.save(item);

        if (messagingTemplate != null) {
            Map<String, Object> wsPayload = Map.of(
                    "type", "ACTION_ITEM_UPDATED",
                    "meetingId", meetingId,
                    "actionItemId", actionItemId,
                    "status", saved.getStatus().name(),
                    "actionItem", saved,
                    "timestamp", System.currentTimeMillis()
            );
            messagingTemplate.convertAndSend("/topic/meetings/" + meetingId + "/action-items", wsPayload);
            messagingTemplate.convertAndSend("/topic/meetings/" + meetingId + "/intelligence", wsPayload);
        }

        return saved;
    }

    public List<String> listDecisions(Long meetingId, User user) {
        verifyAccess(meetingId, user.getId());
        MeetingSummary summary = summaryRepository.findByMeetingId(meetingId).orElse(null);
        if (summary == null) {
            return List.of();
        }
        return fromJsonList(summary.getDecisionsJson());
    }

    @Transactional
    public List<String> addDecision(Long meetingId, String decisionText, User user) {
        verifyAccess(meetingId, user.getId());
        if (decisionText == null || decisionText.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Decision text cannot be empty");
        }

        MeetingSummary summary = summaryRepository.findByMeetingId(meetingId)
                .orElseGet(() -> {
                    MeetingSummary s = new MeetingSummary();
                    s.setMeetingId(meetingId);
                    s.setStatus("COMPLETED");
                    s.setSummary("Decisions tracked for meeting " + meetingId);
                    return s;
                });

        List<String> decisions = new ArrayList<>(fromJsonList(summary.getDecisionsJson()));
        String cleanDecision = decisionText.trim();
        cleanDecision = Character.toUpperCase(cleanDecision.charAt(0)) + cleanDecision.substring(1);
        if (!cleanDecision.endsWith(".") && !cleanDecision.endsWith("!") && !cleanDecision.endsWith("?")) {
            cleanDecision += ".";
        }
        if (!decisions.contains(cleanDecision)) {
            decisions.add(cleanDecision);
        }
        summary.setDecisionsJson(toJson(decisions));
        summaryRepository.save(summary);

        if (messagingTemplate != null) {
            Map<String, Object> wsPayload = Map.of(
                    "type", "DECISIONS_UPDATED",
                    "meetingId", meetingId,
                    "decisions", decisions,
                    "timestamp", System.currentTimeMillis()
            );
            messagingTemplate.convertAndSend("/topic/meetings/" + meetingId + "/decisions", wsPayload);
            messagingTemplate.convertAndSend("/topic/meetings/" + meetingId + "/intelligence", wsPayload);
        }

        return decisions;
    }

    @Transactional
    public List<String> deleteDecision(Long meetingId, int index, User user) {
        verifyAccess(meetingId, user.getId());
        MeetingSummary summary = summaryRepository.findByMeetingId(meetingId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Meeting summary not found"));

        List<String> decisions = new ArrayList<>(fromJsonList(summary.getDecisionsJson()));
        if (index < 0 || index >= decisions.size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid decision index: " + index);
        }

        decisions.remove(index);
        summary.setDecisionsJson(toJson(decisions));
        summaryRepository.save(summary);

        if (messagingTemplate != null) {
            Map<String, Object> wsPayload = Map.of(
                    "type", "DECISIONS_UPDATED",
                    "meetingId", meetingId,
                    "decisions", decisions,
                    "timestamp", System.currentTimeMillis()
            );
            messagingTemplate.convertAndSend("/topic/meetings/" + meetingId + "/decisions", wsPayload);
            messagingTemplate.convertAndSend("/topic/meetings/" + meetingId + "/intelligence", wsPayload);
        }

        return decisions;
    }

    public SummaryDetailView triggerAnalysis(Long meetingId, Long transcriptId, User user) throws IntelligenceException {
        verifyAccess(meetingId, user.getId());

        if (transcriptId != null && transcriptId > 0) {
            MeetingTranscript transcript = transcriptRepository.findById(transcriptId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Transcript not found"));

            if (!transcript.getMeetingId().equals(meetingId)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Transcript does not belong to this meeting");
            }

            if (transcript.getStatus() != TranscriptionStatus.COMPLETED) {
                transcript.setStatus(TranscriptionStatus.COMPLETED);
                transcriptRepository.save(transcript);
            }

            generateIntelligence(transcriptId);
        } else {
            generateOrUpdateMeetingIntelligence(meetingId, true);
        }

        return getSummaryDetail(meetingId, user);
    }

    private void verifyAccess(Long meetingId, Long userId) {
        boolean isMeetingPresent = meetingRepository.existsById(meetingId);
        if (!isMeetingPresent) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Meeting not found");
        }
        boolean isHost = meetingRepository.findById(meetingId)
                .map(m -> m.getHost() != null && m.getHost().getId().equals(userId))
                .orElse(false);
        boolean isParticipant = participantRepository.existsByMeetingIdAndUserId(meetingId, userId);
        boolean isAiRepOwner = aiRepresentativeRepository.findByMeetingIdAndOwnerId(meetingId, userId).isPresent();
        if (!isHost && !isParticipant && !isAiRepOwner) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied");
        }
    }

    private String toJson(Object obj) {
        if (obj == null) return "[]";
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (JsonProcessingException e) {
            log.error("Failed to serialize object to JSON", e);
            return "[]";
        }
    }

    private List<String> fromJsonList(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return objectMapper.readValue(json, new TypeReference<List<String>>() {});
        } catch (JsonProcessingException e) {
            log.error("Failed to parse JSON list", e);
            return List.of();
        }
    }

    private Map<String, Object> fromJsonMap(String json) {
        if (json == null || json.isBlank()) return Map.of();
        try {
            return objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {});
        } catch (JsonProcessingException e) {
            log.error("Failed to parse JSON map", e);
            return Map.of();
        }
    }

    public List<TopicChapter> extractChaptersFromSummary(MeetingSummary summary) {
        if (summary == null) return List.of();
        Map<String, Object> metrics = fromJsonMap(summary.getAnalysisJson());
        if (metrics.containsKey("chapters") && metrics.get("chapters") != null) {
            try {
                return objectMapper.convertValue(metrics.get("chapters"), new TypeReference<List<TopicChapter>>() {});
            } catch (Exception ignored) {}
        }
        List<String> topicStrings = fromJsonList(summary.getTopicsJson());
        List<TopicChapter> fallback = new ArrayList<>();
        long offset = 0L;
        for (String ts : topicStrings) {
            String title = ts;
            String timeRange = "00:00 - 05:00";
            long sMs = offset;
            long eMs = offset + 300000L;
            if (ts.contains(":")) {
                int colonIdx = ts.indexOf(':');
                String prefix = ts.substring(0, colonIdx).trim();
                if (prefix.contains("-")) {
                    timeRange = prefix;
                    title = ts.substring(colonIdx + 1).trim();
                }
            }
            fallback.add(new TopicChapter(title, sMs, eMs, timeRange, title, List.of()));
            offset += 300000L;
        }
        return fallback;
    }

    public List<ParkingQuestion> extractParkingLotFromSummary(MeetingSummary summary) {
        if (summary == null) return List.of();
        Map<String, Object> metrics = fromJsonMap(summary.getAnalysisJson());
        if (metrics.containsKey("parkingLotItems") && metrics.get("parkingLotItems") != null) {
            try {
                return objectMapper.convertValue(metrics.get("parkingLotItems"), new TypeReference<List<ParkingQuestion>>() {});
            } catch (Exception ignored) {}
        }
        List<String> questionStrings = fromJsonList(summary.getQuestionsJson());
        List<ParkingQuestion> fallback = new ArrayList<>();
        long id = 1L;
        for (String qs : questionStrings) {
            String status = "UNANSWERED";
            String qText = qs;
            if (qs.startsWith("[") && qs.contains("]")) {
                int endBracket = qs.indexOf(']');
                status = qs.substring(1, endBracket).trim().toUpperCase();
                qText = qs.substring(endBracket + 1).trim();
            }
            fallback.add(new ParkingQuestion(id++, qText, "Team", 0L, "00:00", status, "Extracted from meeting questions"));
        }
        return fallback;
    }

    public List<TopicChapter> listChapters(Long meetingId, User user) {
        verifyAccess(meetingId, user.getId());
        MeetingSummary summary = summaryRepository.findByMeetingId(meetingId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Summary not found"));
        return extractChaptersFromSummary(summary);
    }

    public List<ParkingQuestion> listParkingQuestions(Long meetingId, User user) {
        verifyAccess(meetingId, user.getId());
        MeetingSummary summary = summaryRepository.findByMeetingId(meetingId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Summary not found"));
        return extractParkingLotFromSummary(summary);
    }

    @Transactional
    public List<ParkingQuestion> addParkingQuestion(Long meetingId, String question, String askedBy, String status, User user) {
        verifyAccess(meetingId, user.getId());
        MeetingSummary summary = summaryRepository.findByMeetingId(meetingId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Summary not found"));

        List<ParkingQuestion> items = new ArrayList<>(extractParkingLotFromSummary(summary));
        long newId = items.isEmpty() ? 1L : (items.stream().mapToLong(ParkingQuestion::id).max().orElse(0L) + 1);
        String finalAskedBy = (askedBy != null && !askedBy.isBlank()) ? askedBy.trim() : user.getName();
        String finalStatus = (status != null && !status.isBlank()) ? status.trim().toUpperCase() : "UNANSWERED";
        String cleanQ = question != null ? question.trim() : "Unspecified question";
        if (!cleanQ.endsWith("?")) cleanQ += "?";

        ParkingQuestion newItem = new ParkingQuestion(
                newId,
                cleanQ,
                finalAskedBy,
                0L,
                "00:00",
                finalStatus,
                "Added manually by " + user.getName()
        );
        items.add(newItem);

        Map<String, Object> metrics = new HashMap<>(fromJsonMap(summary.getAnalysisJson()));
        metrics.put("parkingLotItems", items);
        summary.setAnalysisJson(toJson(metrics));

        List<String> qStrings = items.stream().map(q -> "[" + q.status() + "] " + q.question()).toList();
        summary.setQuestionsJson(toJson(qStrings));
        summaryRepository.save(summary);

        if (messagingTemplate != null) {
            Map<String, Object> wsPayload = Map.of(
                    "type", "PARKING_LOT_UPDATED",
                    "meetingId", meetingId,
                    "parkingLotItems", items,
                    "timestamp", System.currentTimeMillis()
            );
            messagingTemplate.convertAndSend("/topic/meetings/" + meetingId + "/parking-lot", wsPayload);
            messagingTemplate.convertAndSend("/topic/meetings/" + meetingId + "/intelligence", wsPayload);
        }

        return items;
    }

    @Transactional
    public List<ParkingQuestion> updateParkingQuestionStatus(Long meetingId, int index, String status, String notes, User user) {
        verifyAccess(meetingId, user.getId());
        MeetingSummary summary = summaryRepository.findByMeetingId(meetingId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Summary not found"));

        List<ParkingQuestion> items = new ArrayList<>(extractParkingLotFromSummary(summary));
        if (index < 0 || index >= items.size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid parking lot index: " + index);
        }

        ParkingQuestion current = items.get(index);
        String newStatus = (status != null && !status.isBlank()) ? status.trim().toUpperCase() : current.status();
        String newNotes = (notes != null) ? notes : current.notes();

        ParkingQuestion updated = new ParkingQuestion(
                current.id(),
                current.question(),
                current.askedBy(),
                current.timestampMs(),
                current.timeFormatted(),
                newStatus,
                newNotes
        );
        items.set(index, updated);

        Map<String, Object> metrics = new HashMap<>(fromJsonMap(summary.getAnalysisJson()));
        metrics.put("parkingLotItems", items);
        summary.setAnalysisJson(toJson(metrics));

        List<String> qStrings = items.stream().map(q -> "[" + q.status() + "] " + q.question()).toList();
        summary.setQuestionsJson(toJson(qStrings));
        summaryRepository.save(summary);

        if (messagingTemplate != null) {
            Map<String, Object> wsPayload = Map.of(
                    "type", "PARKING_LOT_UPDATED",
                    "meetingId", meetingId,
                    "parkingLotItems", items,
                    "timestamp", System.currentTimeMillis()
            );
            messagingTemplate.convertAndSend("/topic/meetings/" + meetingId + "/parking-lot", wsPayload);
            messagingTemplate.convertAndSend("/topic/meetings/" + meetingId + "/intelligence", wsPayload);
        }

        return items;
    }

    @Transactional
    public List<ParkingQuestion> deleteParkingQuestion(Long meetingId, int index, User user) {
        verifyAccess(meetingId, user.getId());
        MeetingSummary summary = summaryRepository.findByMeetingId(meetingId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Summary not found"));

        List<ParkingQuestion> items = new ArrayList<>(extractParkingLotFromSummary(summary));
        if (index < 0 || index >= items.size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid parking lot index: " + index);
        }

        items.remove(index);

        Map<String, Object> metrics = new HashMap<>(fromJsonMap(summary.getAnalysisJson()));
        metrics.put("parkingLotItems", items);
        summary.setAnalysisJson(toJson(metrics));

        List<String> qStrings = items.stream().map(q -> "[" + q.status() + "] " + q.question()).toList();
        summary.setQuestionsJson(toJson(qStrings));
        summaryRepository.save(summary);

        if (messagingTemplate != null) {
            Map<String, Object> wsPayload = Map.of(
                    "type", "PARKING_LOT_UPDATED",
                    "meetingId", meetingId,
                    "parkingLotItems", items,
                    "timestamp", System.currentTimeMillis()
            );
            messagingTemplate.convertAndSend("/topic/meetings/" + meetingId + "/parking-lot", wsPayload);
            messagingTemplate.convertAndSend("/topic/meetings/" + meetingId + "/intelligence", wsPayload);
        }

        return items;
    }

    /**
     * Answers an ad-hoc participant question about the meeting using the transcript and Gemini AI.
     */
    public String askMeetingAssistant(Long meetingId, String question, User user) {
        verifyAccess(meetingId, user.getId());

        Meeting meeting = meetingRepository.findById(meetingId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Meeting not found"));

        List<MeetingTranscript> transcripts = transcriptRepository.findByMeetingId(meetingId);
        StringBuilder contextBuilder = new StringBuilder();
        contextBuilder.append("Meeting Title: ").append(meeting.getTitle()).append("\n");
        if (meeting.getDescription() != null && !meeting.getDescription().isBlank()) {
            contextBuilder.append("Agenda / Description: ").append(meeting.getDescription()).append("\n");
        }

        String transcriptText = transcripts.stream()
                .map(MeetingTranscript::getFullText)
                .filter(t -> t != null && !t.isBlank())
                .collect(Collectors.joining("\n"));
        if (!transcriptText.isBlank()) {
            contextBuilder.append("Spoken Transcript:\n").append(transcriptText).append("\n");
        }

        if (translationRepository != null) {
            List<com.meetmind.meetmind_backend.translation.LiveTranslation> translations =
                    translationRepository.findByMeetingIdOrderByCreatedAtAsc(meetingId);
            if (!translations.isEmpty() && transcriptText.isBlank()) {
                contextBuilder.append("Live Speech Translation Stream:\n");
                for (var t : translations) {
                    String line = (t.getSourceText() != null && !t.getSourceText().isBlank()) ? t.getSourceText() : t.getTranslatedText();
                    contextBuilder.append(t.getSpeaker()).append(": ").append(line).append("\n");
                }
            }
        }

        if (chatMessageRepository != null) {
            try {
                var chatPage = chatMessageRepository.findByMeetingIdAndDeletedFalse(meetingId, org.springframework.data.domain.Pageable.unpaged());
                var msgs = chatPage.getContent();
                if (!msgs.isEmpty()) {
                    contextBuilder.append("Meeting In-Call Chat:\n");
                    for (var m : msgs) {
                        String sender = resolveSenderName(m.getSenderId());
                        contextBuilder.append(sender).append(": ").append(m.getMessage()).append("\n");
                    }
                }
            } catch (Exception ignored) {}
        }

        Optional<MeetingSummary> summaryOpt = summaryRepository.findByMeetingId(meetingId);
        summaryOpt.ifPresent(s -> {
            if (s.getSummary() != null && !s.getSummary().isBlank()) {
                contextBuilder.append("Current AI Synthesis Summary: ").append(s.getSummary()).append("\n");
            }
        });

        String fullContext = contextBuilder.toString().trim();

        if (geminiService != null && geminiService.isAvailable()) {
            try {
                log.info("MeetingIntelligenceService: Answering assistant query for meeting {}: '{}'", meetingId, question);
                return geminiService.askMeetingAssistant(fullContext, question);
            } catch (Exception e) {
                log.error("MeetingIntelligenceService: Gemini assistant query failed: {}", e.getMessage());
            }
        }

        // Local fallback response
        return "Based on meeting '" + meeting.getTitle() + "': " +
                (summaryOpt.isPresent() && !summaryOpt.get().getSummary().isBlank()
                        ? summaryOpt.get().getSummary()
                        : "The meeting session is active. Live discussions and chat messages are being synthesized by MeetMind AI.");
    }

    public record SummaryDetailView(
            Long id,
            Long meetingId,
            Long transcriptId,
            String summary,
            List<String> keyPoints,
            List<String> decisions,
            List<String> topics,
            List<String> questions,
            Map<String, Object> analysisMetrics,
            List<ActionItem> actionItems,
            String status,
            String providerName,
            String modelMetadata,
            java.time.LocalDateTime createdAt,
            List<TopicChapter> chapters,
            List<ParkingQuestion> parkingLotItems
    ) {
        public SummaryDetailView(
                Long id, Long meetingId, Long transcriptId, String summary,
                List<String> keyPoints, List<String> decisions, List<String> topics,
                List<String> questions, Map<String, Object> analysisMetrics,
                List<ActionItem> actionItems, String status, String providerName,
                String modelMetadata, java.time.LocalDateTime createdAt
        ) {
            this(id, meetingId, transcriptId, summary, keyPoints, decisions, topics, questions,
                 analysisMetrics, actionItems, status, providerName, modelMetadata, createdAt,
                 List.of(), List.of());
        }
    }
}
