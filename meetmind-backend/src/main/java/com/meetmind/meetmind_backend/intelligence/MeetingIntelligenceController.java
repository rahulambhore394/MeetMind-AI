package com.meetmind.meetmind_backend.intelligence;

import com.meetmind.meetmind_backend.intelligence.dto.ComprehensiveMeetingReportDto;
import com.meetmind.meetmind_backend.intelligence.dto.MeetingReportSummaryDto;
import com.meetmind.meetmind_backend.meeting.Meeting;
import com.meetmind.meetmind_backend.meeting.MeetingRepository;
import com.meetmind.meetmind_backend.user.User;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

@RestController
public class MeetingIntelligenceController {

    private final MeetingIntelligenceService intelligenceService;
    private final MeetingRepository meetingRepository;

    public MeetingIntelligenceController(
            MeetingIntelligenceService intelligenceService,
            MeetingRepository meetingRepository
    ) {
        this.intelligenceService = intelligenceService;
        this.meetingRepository = meetingRepository;
    }

    private Long resolveMeetingId(String meetingIdOrCode) {
        if (meetingIdOrCode == null || meetingIdOrCode.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Meeting identifier is required");
        }
        String clean = meetingIdOrCode.trim();
        try {
            Long numericId = Long.parseLong(clean);
            if (meetingRepository.existsById(numericId)) {
                return numericId;
            }
        } catch (NumberFormatException ignored) {}

        return meetingRepository.findByMeetingCode(clean)
                .map(Meeting::getId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Meeting not found with code or id: " + clean));
    }

    @GetMapping("/api/meetings/reports/all")
    public ResponseEntity<List<MeetingReportSummaryDto>> getAllMeetingReports(
            Authentication authentication
    ) {
        User user = extractUser(authentication);
        List<MeetingReportSummaryDto> reports = intelligenceService.getAllMeetingReports(user);
        return ResponseEntity.ok(reports);
    }

    @GetMapping("/api/meetings/{meetingId}/comprehensive-report")
    public ResponseEntity<ComprehensiveMeetingReportDto> getComprehensiveReport(
            @PathVariable String meetingId,
            Authentication authentication
    ) {
        User user = extractUser(authentication);
        Long id = resolveMeetingId(meetingId);
        ComprehensiveMeetingReportDto report = intelligenceService.getComprehensiveReport(id, user);
        return ResponseEntity.ok(report);
    }

    @GetMapping("/api/meetings/{meetingId}/intelligence")
    public ResponseEntity<MeetingIntelligenceService.SummaryDetailView> getIntelligenceSummary(
            @PathVariable String meetingId,
            Authentication authentication
    ) {
        User user = extractUser(authentication);
        Long id = resolveMeetingId(meetingId);
        MeetingIntelligenceService.SummaryDetailView summary = intelligenceService.getSummaryDetail(id, user);
        return ResponseEntity.ok(summary);
    }

    @GetMapping("/api/meetings/{meetingId}/decisions")
    public ResponseEntity<List<String>> listDecisions(
            @PathVariable String meetingId,
            Authentication authentication
    ) {
        User user = extractUser(authentication);
        Long id = resolveMeetingId(meetingId);
        List<String> decisions = intelligenceService.listDecisions(id, user);
        return ResponseEntity.ok(decisions);
    }

    @PostMapping("/api/meetings/{meetingId}/decisions")
    public ResponseEntity<List<String>> addDecision(
            @PathVariable String meetingId,
            @RequestBody Map<String, String> body,
            Authentication authentication
    ) {
        User user = extractUser(authentication);
        Long id = resolveMeetingId(meetingId);
        String decisionText = body != null ? body.get("decision") : null;
        if (decisionText == null && body != null) {
            decisionText = body.get("text");
        }
        List<String> decisions = intelligenceService.addDecision(id, decisionText, user);
        return ResponseEntity.ok(decisions);
    }

    @DeleteMapping("/api/meetings/{meetingId}/decisions/{decisionIndex}")
    public ResponseEntity<List<String>> deleteDecision(
            @PathVariable String meetingId,
            @PathVariable int decisionIndex,
            Authentication authentication
    ) {
        User user = extractUser(authentication);
        Long id = resolveMeetingId(meetingId);
        List<String> decisions = intelligenceService.deleteDecision(id, decisionIndex, user);
        return ResponseEntity.ok(decisions);
    }

    @GetMapping("/api/meetings/{meetingId}/chapters")
    public ResponseEntity<List<TopicChapter>> listChapters(
            @PathVariable String meetingId,
            Authentication authentication
    ) {
        User user = extractUser(authentication);
        Long id = resolveMeetingId(meetingId);
        List<TopicChapter> chapters = intelligenceService.listChapters(id, user);
        return ResponseEntity.ok(chapters);
    }

    @GetMapping("/api/meetings/{meetingId}/parking-lot")
    public ResponseEntity<List<ParkingQuestion>> listParkingLot(
            @PathVariable String meetingId,
            Authentication authentication
    ) {
        User user = extractUser(authentication);
        Long id = resolveMeetingId(meetingId);
        List<ParkingQuestion> items = intelligenceService.listParkingQuestions(id, user);
        return ResponseEntity.ok(items);
    }

    @PostMapping("/api/meetings/{meetingId}/parking-lot")
    public ResponseEntity<List<ParkingQuestion>> addParkingQuestion(
            @PathVariable String meetingId,
            @RequestBody Map<String, String> body,
            Authentication authentication
    ) {
        User user = extractUser(authentication);
        Long id = resolveMeetingId(meetingId);
        String question = body != null ? body.get("question") : null;
        String askedBy = body != null ? body.get("askedBy") : null;
        String status = body != null ? body.get("status") : "UNANSWERED";
        List<ParkingQuestion> items = intelligenceService.addParkingQuestion(id, question, askedBy, status, user);
        return ResponseEntity.ok(items);
    }

    @PatchMapping("/api/meetings/{meetingId}/parking-lot/{questionIndex}")
    public ResponseEntity<List<ParkingQuestion>> updateParkingQuestion(
            @PathVariable String meetingId,
            @PathVariable int questionIndex,
            @RequestBody Map<String, String> body,
            Authentication authentication
    ) {
        User user = extractUser(authentication);
        Long id = resolveMeetingId(meetingId);
        String status = body != null ? body.get("status") : null;
        String notes = body != null ? body.get("notes") : null;
        List<ParkingQuestion> items = intelligenceService.updateParkingQuestionStatus(id, questionIndex, status, notes, user);
        return ResponseEntity.ok(items);
    }

    @DeleteMapping("/api/meetings/{meetingId}/parking-lot/{questionIndex}")
    public ResponseEntity<List<ParkingQuestion>> deleteParkingQuestion(
            @PathVariable String meetingId,
            @PathVariable int questionIndex,
            Authentication authentication
    ) {
        User user = extractUser(authentication);
        Long id = resolveMeetingId(meetingId);
        List<ParkingQuestion> items = intelligenceService.deleteParkingQuestion(id, questionIndex, user);
        return ResponseEntity.ok(items);
    }

    @GetMapping("/api/meetings/{meetingId}/action-items")
    public ResponseEntity<List<ActionItem>> listActionItems(
            @PathVariable String meetingId,
            Authentication authentication
    ) {
        User user = extractUser(authentication);
        Long id = resolveMeetingId(meetingId);
        List<ActionItem> actionItems = intelligenceService.listActionItems(id, user);
        return ResponseEntity.ok(actionItems);
    }

    @PatchMapping("/api/meetings/{meetingId}/action-items/{actionItemId}")
    public ResponseEntity<ActionItem> updateActionItemStatus(
            @PathVariable String meetingId,
            @PathVariable Long actionItemId,
            @RequestBody Map<String, Object> body,
            Authentication authentication
    ) {
        User user = extractUser(authentication);
        Long id = resolveMeetingId(meetingId);
        String statusStr = null;
        if (body != null) {
            if (body.containsKey("status") && body.get("status") != null) {
                statusStr = body.get("status").toString().trim();
            } else if (body.containsKey("completed") && body.get("completed") != null) {
                boolean isDone = Boolean.parseBoolean(body.get("completed").toString());
                statusStr = isDone ? "COMPLETED" : "PENDING";
            } else if (body.containsKey("isCompleted") && body.get("isCompleted") != null) {
                boolean isDone = Boolean.parseBoolean(body.get("isCompleted").toString());
                statusStr = isDone ? "COMPLETED" : "PENDING";
            }
        }

        if (statusStr == null || statusStr.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "status or completed boolean is required");
        }

        ActionItemStatus status;
        try {
            status = ActionItemStatus.valueOf(statusStr.toUpperCase());
        } catch (IllegalArgumentException e) {
            if ("OPEN".equalsIgnoreCase(statusStr)) {
                status = ActionItemStatus.PENDING;
            } else {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid status: " + statusStr);
            }
        }

        ActionItem updated = intelligenceService.updateActionItemStatus(id, actionItemId, status, user);
        return ResponseEntity.ok(updated);
    }

    @PostMapping({"/api/meetings/{meetingId}/intelligence/generate", "/api/meetings/{meetingId}/intelligence/analyze"})
    public ResponseEntity<MeetingIntelligenceService.SummaryDetailView> triggerAnalysis(
            @PathVariable String meetingId,
            @RequestParam(value = "transcriptId", required = false) Long queryTranscriptId,
            @RequestBody(required = false) Map<String, Object> requestBody,
            Authentication authentication
    ) {
        User user = extractUser(authentication);
        Long id = resolveMeetingId(meetingId);
        Long transcriptId = queryTranscriptId;
        if (transcriptId == null && requestBody != null && requestBody.containsKey("transcriptId")) {
            Object raw = requestBody.get("transcriptId");
            if (raw instanceof Number n) {
                transcriptId = n.longValue();
            } else if (raw != null) {
                try {
                    transcriptId = Long.parseLong(raw.toString());
                } catch (NumberFormatException ignored) {}
            }
        }

        if (transcriptId != null && transcriptId > 0) {
            try {
                MeetingIntelligenceService.SummaryDetailView summary = intelligenceService.triggerAnalysis(id, transcriptId, user);
                return ResponseEntity.ok(summary);
            } catch (Exception e) {
                // fallback to auto-generation
            }
        }

        intelligenceService.autoGenerateSummaryOnMeetingEnd(id);
        return ResponseEntity.ok(intelligenceService.getSummaryDetail(id, user));
    }

    @PostMapping("/api/meetings/{meetingId}/assistant/ask")
    public ResponseEntity<Map<String, String>> askAssistant(
            @PathVariable String meetingId,
            @RequestBody Map<String, String> body,
            Authentication authentication
    ) {
        User user = extractUser(authentication);
        Long id = resolveMeetingId(meetingId);
        String question = body != null ? body.get("question") : null;
        if (question == null || question.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Question cannot be blank");
        }
        String answer = intelligenceService.askMeetingAssistant(id, question, user);
        return ResponseEntity.ok(Map.of("question", question, "answer", answer));
    }

    private User extractUser(Authentication authentication) {
        if (authentication == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Unauthenticated user");
        }
        if (authentication.getPrincipal() instanceof User user) {
            return user;
        }
        if (authentication.getPrincipal() instanceof com.meetmind.meetmind_backend.auth.UserPrincipal up) {
            return up.getUser();
        }
        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid user authentication");
    }
}
