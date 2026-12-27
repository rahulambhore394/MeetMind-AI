package com.meetmind.meetmind_backend.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.meetmind.meetmind_backend.representative.dto.PredefinedQa;
import com.meetmind.meetmind_backend.transcription.TranscriptSegment;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;

/**
 * Centralized Google Gemini AI Service for MeetMind AI.
 * Powers:
 * 1. Meeting Intelligence (Executive Brief, Key Takeaways, Decisions, Action
 * Items, Chapters, Sentiment)
 * 2. Autonomous AI Representative / Proxy (Persona-driven spoken responses
 * during live meetings)
 * 3. High-Fidelity Multilingual Live Translation
 * 4. Interactive In-Meeting Q&A Assistant ("Ask Meeting AI")
 */
@Service
public class GeminiService {

    private static final Logger log = LoggerFactory.getLogger(GeminiService.class);

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    @Value("${intelligence.gemini.api-key:${GEMINI_API_KEY:}}")
    private String apiKey;

    @Value("${intelligence.gemini.model:${GEMINI_MODEL:gemini-3.5-flash-lite}}")
    private String model;

    public GeminiService(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(30))
                .build();
    }

    /**
     * Checks if a valid Google Gemini API key has been provided.
     */
    public boolean isAvailable() {
        return apiKey != null
                && !apiKey.trim().isEmpty()
                && !apiKey.contains("your-")
                && !apiKey.startsWith("${")
                && apiKey.trim().length() > 10;
    }

    private List<String> candidateModels() {
        List<String> models = new ArrayList<>();
        String primary = getModel();
        models.add(primary);
        for (String fallback : List.of("gemini-3.5-flash-lite", "gemini-3.5-flash", "gemini-2.5-flash")) {
            if (!models.contains(fallback)) {
                models.add(fallback);
            }
        }
        return models;
    }

    private String extractTextFromResponse(String responseBody) throws Exception {
        JsonNode root = objectMapper.readTree(responseBody);
        JsonNode partsNode = root.path("candidates").path(0).path("content").path("parts");
        StringBuilder sb = new StringBuilder();
        if (partsNode.isArray()) {
            for (JsonNode part : partsNode) {
                if (part.has("text") && !part.path("text").asText().isBlank() && !part.path("thought").asBoolean(false)) {
                    sb.append(part.path("text").asText());
                }
            }
        }
        String result = sb.toString().trim();
        if (result.isEmpty() && partsNode.isArray() && partsNode.size() > 0) {
            result = partsNode.get(0).path("text").asText().trim();
        }
        return result;
    }

    public String getModel() {
        return model != null && !model.isBlank() ? model : "gemini-3.5-flash-lite";
    }

    /**
     * Executes content generation against Google Gemini v1beta API with automatic model fallback.
     */
    public String executeGenerateContent(String prompt, String systemInstruction, boolean jsonMode, double temperature)
            throws Exception {
        if (!isAvailable()) {
            throw new IllegalStateException("Gemini API key is not configured.");
        }

        Map<String, Object> payload = new LinkedHashMap<>();

        // 1. Optional System Instruction
        if (systemInstruction != null && !systemInstruction.isBlank()) {
            Map<String, Object> sysPart = Map.of("text", systemInstruction.trim());
            payload.put("system_instruction", Map.of("parts", List.of(sysPart)));
        }

        // 2. User prompt content
        Map<String, Object> userPart = Map.of("text", prompt);
        Map<String, Object> content = Map.of("parts", List.of(userPart));
        payload.put("contents", List.of(content));

        // 3. Generation configuration
        Map<String, Object> genConfig = new LinkedHashMap<>();
        genConfig.put("temperature", Math.max(0.0, Math.min(1.0, temperature)));
        if (jsonMode) {
            genConfig.put("response_mime_type", "application/json");
        }
        payload.put("generationConfig", genConfig);

        String jsonPayload = objectMapper.writeValueAsString(payload);
        List<String> candidateModels = candidateModels();
        String primary = candidateModels.get(0);

        Exception lastException = null;
        for (String targetModel : candidateModels) {
            try {
                String url = "https://generativelanguage.googleapis.com/v1beta/models/" + targetModel + ":generateContent?key="
                        + apiKey.trim();

                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(url))
                        .header("Content-Type", "application/json")
                        .timeout(Duration.ofSeconds(60))
                        .POST(HttpRequest.BodyPublishers.ofString(jsonPayload, StandardCharsets.UTF_8))
                        .build();

                HttpResponse<String> response = httpClient.send(request,
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

                if (response.statusCode() >= 200 && response.statusCode() < 300) {
                    String result = extractTextFromResponse(response.body());
                    if (!result.isEmpty()) {
                        if (!targetModel.equals(primary)) {
                            log.info("Gemini API call succeeded using fallback model '{}' (primary '{}' was unavailable)",
                                    targetModel, primary);
                        }
                        return result;
                    }
                } else {
                    log.warn("Gemini model '{}' returned HTTP {}: {}. Attempting fallback...",
                            targetModel, response.statusCode(), response.body());
                }
            } catch (Exception e) {
                log.warn("Gemini model '{}' failed with exception: {}. Attempting fallback...",
                        targetModel, e.getMessage());
                lastException = e;
            }
        }

        throw new IllegalStateException("All Gemini models failed. Last exception: "
                + (lastException != null ? lastException.getMessage() : "HTTP error"));
    }

    /**
     * Synthesizes comprehensive executive meeting intelligence in structured JSON.
     */
    public String synthesizeMeetingIntelligenceJson(String fullText) throws Exception {
        String systemInstruction = """
                You are the Chief Intelligence Analyst for MeetMind AI.
                Analyze the complete meeting transcript and extract structured, actionable intelligence.
                Be definitive, precise, and concise. Avoid vague generic summaries.
                """;

        String prompt = """
                Extract comprehensive meeting intelligence from the transcript below into valid JSON.

                Required JSON structure:
                {
                  "summary": "Strictly 3 to 5 sentences. Must synthesize: (1) meeting purpose/agenda, (2) key challenges or discussions, (3) definitive decisions reached, (4) timeline or next action steps.",
                  "keyPoints": ["4 to 6 concise high-impact bulleted takeaways summarizing key milestones, metrics, or technical updates"],
                  "decisions": ["Array of definitive consensus resolutions (e.g. 'Approved Q4 budget increase of $50k', 'Selected PostgreSQL over MongoDB for persistence layer')"],
                  "actionItems": [
                    {
                      "description": "Specific task to complete",
                      "assignedUser": "Assignee name if mentioned or null",
                      "dueDate": "Deadline / timeline if mentioned or null",
                      "status": "PENDING"
                    }
                  ],
                  "topics": ["Key high-level discussion topics"],
                  "questions": ["Any unresolved or open questions left for follow-up"],
                  "sentiment": {
                    "overall": "POSITIVE, NEUTRAL, or CRITICAL",
                    "engagementScore": 85,
                    "notes": "Brief one-sentence sentiment overview"
                  }
                }

                Transcript:
                """
                + fullText;

        return executeGenerateContent(prompt, systemInstruction, true, 0.2);
    }

    /**
     * Generates a spoken persona-driven response for the AI Representative during a
     * live meeting.
     */
    public String generateProxySpokenResponse(
            String ownerName,
            List<String> monitoredTopics,
            List<String> monitoredQuestions,
            List<PredefinedQa> predefinedQa,
            String incomingMessage,
            String recentContext) throws Exception {
        String systemInstruction = String.format(
                """
                        You are the autonomous AI Representative speaking on behalf of %s in an active business meeting.
                        %s is currently not in the call, and you are authorized to represent them accurately.

                        Guidelines:
                        - Always begin naturally as their representative: e.g. "Speaking for %s:", "On behalf of %s:", or "Hi team, on behalf of %s:".
                        - Keep your spoken response brief, articulate, and conversational (1 to 3 sentences maximum) suitable for Text-to-Speech synthesis.
                        - If the inquiry matches %s's monitored topics or predefined knowledge base, provide the correct factual answer.
                        - If you do not have sufficient information, state professionally that you have logged the inquiry and %s will follow up immediately after the call.
                        - Never invent false deadlines, budgets, or commitments not supported by the knowledge base.
                        """,
                ownerName, ownerName, ownerName, ownerName, ownerName, ownerName, ownerName);

        StringBuilder sb = new StringBuilder();
        sb.append("Representative Knowledge Base:\n");
        if (monitoredTopics != null && !monitoredTopics.isEmpty()) {
            sb.append("- Monitored Topics: ").append(String.join(", ", monitoredTopics)).append("\n");
        }
        if (monitoredQuestions != null && !monitoredQuestions.isEmpty()) {
            sb.append("- Monitored Questions: ").append(String.join("; ", monitoredQuestions)).append("\n");
        }
        if (predefinedQa != null && !predefinedQa.isEmpty()) {
            sb.append("- Predefined Q&A:\n");
            for (PredefinedQa qa : predefinedQa) {
                sb.append("  * Question: ").append(qa.question()).append(" -> Answer: ").append(qa.answer())
                        .append("\n");
            }
        }
        if (recentContext != null && !recentContext.isBlank()) {
            sb.append("\nRecent Meeting Context:\n").append(recentContext).append("\n");
        }
        sb.append("\nParticipant's Inquiry in Meeting:\n\"").append(incomingMessage).append("\"\n\n");
        sb.append("Formulate your spoken response now:");

        String response = executeGenerateContent(sb.toString(), systemInstruction, false, 0.3);
        return response != null ? response.trim() : "";
    }

    /**
     * High-accuracy conversational translation using Gemini.
     */
    public String translateLiveTranscript(String text, String sourceLanguage, String targetLanguage) throws Exception {
        String systemInstruction = "You are a professional real-time simultaneous meeting interpreter.";
        String prompt = String.format(
                "Translate the following spoken meeting text accurately from %s to %s. Preserve technical jargon, speaker emotion, and natural conversational cadence. Return ONLY the translated text without commentary:\n\n%s",
                sourceLanguage, targetLanguage, text);
        String translated = executeGenerateContent(prompt, systemInstruction, false, 0.1);
        return translated != null ? translated.trim() : text;
    }

    /**
     * Interactive In-Meeting Q&A ("Ask Meeting AI").
     */
    public String askMeetingAssistant(String meetingTranscript, String question) throws Exception {
        String systemInstruction = """
                You are the in-meeting AI Copilot for MeetMind AI.
                Answer participant questions accurately using ONLY the discussion transcript provided.
                If the transcript does not contain the answer, state that clearly and suggest who in the meeting might know.
                Keep answers direct, actionable, and formatted in clean markdown.
                """;

        String prompt = String.format("""
                Meeting Transcript:
                \"\"\"
                %s
                \"\"\"

                Question:
                %s
                """, meetingTranscript, question);

        return executeGenerateContent(prompt, systemInstruction, false, 0.2);
    }

    /**
     * Fast inline-audio transcription for short live speech chunks (2-5s WAV/AAC).
     * Avoids the Files API roundtrip so live subtitles and translations stay sub-2s.
     */
    public String transcribeShortAudioBytes(byte[] audioBytes, String mimeType, String languageHint)
            throws Exception {
        if (!isAvailable()) {
            throw new IllegalStateException("Gemini API key is not configured.");
        }
        if (audioBytes == null || audioBytes.length < 100) {
            return "";
        }

        String safeMime = (mimeType != null && !mimeType.isBlank()) ? mimeType : "audio/wav";
        String base64Audio = Base64.getEncoder().encodeToString(audioBytes);
        String langLabel = (languageHint != null && !languageHint.isBlank()) ? languageHint : "auto";

        Map<String, Object> inlinePart = Map.of("inline_data", Map.of(
                "mime_type", safeMime,
                "data", base64Audio));
        Map<String, Object> promptPart = Map.of("text",
                "Transcribe ONLY the clear spoken words in this short meeting audio clip "
                        + "(expected language hint: " + langLabel + "). "
                        + "Return ONLY the spoken text with no timestamps, labels, quotes, or markdown. "
                        + "If there is only silence, breathing, or background noise with no clear speech, return [SILENCE].");

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("contents", List.of(Map.of("parts", List.of(inlinePart, promptPart))));
        payload.put("generationConfig", Map.of(
                "temperature", 0.0,
                "maxOutputTokens", 512));

        String jsonPayload = objectMapper.writeValueAsString(payload);
        Exception lastException = null;
        for (String targetModel : candidateModels()) {
            try {
                String url = "https://generativelanguage.googleapis.com/v1beta/models/" + targetModel
                        + ":generateContent?key=" + apiKey.trim();
                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(url))
                        .header("Content-Type", "application/json")
                        .timeout(Duration.ofSeconds(25))
                        .POST(HttpRequest.BodyPublishers.ofString(jsonPayload, StandardCharsets.UTF_8))
                        .build();

                HttpResponse<String> response = httpClient.send(request,
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (response.statusCode() >= 200 && response.statusCode() < 300) {
                    String text = extractTextFromResponse(response.body()).trim();
                    if (text.isEmpty() || text.equalsIgnoreCase("[SILENCE]") || text.contains("[SILENCE]")) {
                        return "";
                    }
                    return text;
                }
                log.warn("Gemini inline audio '{}' returned HTTP {}: {}",
                        targetModel, response.statusCode(), apiErrorMessage(response.body()));
            } catch (Exception e) {
                log.warn("Gemini inline audio '{}' failed: {}", targetModel, e.getMessage());
                lastException = e;
            }
        }
        if (lastException != null) {
            throw lastException;
        }
        return "";
    }

    /**
     * Transcribes a meeting recording using Gemini's native audio understanding.
     *
     * <p>
     * The file is pushed through the Files API rather than inlined, so long
     * recordings are not
     * capped by the inline request size limit, and then referenced from a
     * {@code generateContent}
     * call that must answer with timestamped JSON segments. This keeps server-side
     * transcription
     * working without a local speech model (Vosk needs a separate
     * multi-hundred-megabyte download
     * per language, and cannot decode m4a/mp4 without an extra codec).
     *
     * @return the raw JSON text produced by the model (see
     *         {@code transcriptionPrompt})
     */
    public String transcribeAudio(Path audioPath, String language) throws Exception {
        if (!isAvailable()) {
            throw new IllegalStateException("Gemini API key is not configured.");
        }
        if (audioPath == null || !Files.exists(audioPath)) {
            throw new IllegalStateException("Audio file not found: " + audioPath);
        }

        String mimeType = detectAudioMimeType(audioPath);
        String fileUri = uploadFile(audioPath, mimeType);

        Map<String, Object> filePart = Map.of("file_data", Map.of(
                "mime_type", mimeType,
                "file_uri", fileUri));
        Map<String, Object> instruction = Map.of("text", transcriptionPrompt(language));

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("contents", List.of(Map.of("parts", List.of(filePart, instruction))));
        payload.put("generationConfig", Map.of(
                "temperature", 0.0,
                "response_mime_type", "application/json",
                "maxOutputTokens", 65536));

        String requestBody = objectMapper.writeValueAsString(payload);
        HttpResponse<String> response = null;
        String lastError = "no response";
        for (String targetModel : candidateModels()) {
            String url = "https://generativelanguage.googleapis.com/v1beta/models/" + targetModel
                    + ":generateContent?key=" + apiKey.trim();

            final int maxAttempts = 3;
            for (int attempt = 1; attempt <= maxAttempts; attempt++) {
                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(url))
                        .header("Content-Type", "application/json")
                        .timeout(Duration.ofMinutes(10))
                        .POST(HttpRequest.BodyPublishers.ofString(requestBody, StandardCharsets.UTF_8))
                        .build();

                response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                int code = response.statusCode();
                if (code >= 200 && code < 300) {
                    break;
                }
                lastError = "HTTP " + code + ": " + apiErrorMessage(response.body());
                boolean retryable = code == 429 || code == 500 || code == 502 || code == 503 || code == 504;
                if (!retryable || attempt == maxAttempts) {
                    log.warn("Gemini transcription model '{}' failed ({}) — trying next fallback model if any",
                            targetModel, lastError);
                    break;
                }
                long backoffMs = code == 429
                        ? Math.min(30_000L, 10_000L * attempt)
                        : Math.min(15_000L, 2_000L * (1L << (attempt - 1)));
                log.warn("Gemini transcription '{}' attempt {}/{} failed with HTTP {} — retrying in {} ms",
                        targetModel, attempt, maxAttempts, code, backoffMs);
                Thread.sleep(backoffMs);
            }
            if (response != null && response.statusCode() >= 200 && response.statusCode() < 300) {
                break;
            }
        }

        if (response == null || response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IllegalStateException("Gemini transcription failed: " + lastError);
        }

        JsonNode root = objectMapper.readTree(response.body());
        if (root.path("candidates").isEmpty()) {
            throw new IllegalStateException(
                    "Gemini returned no transcription candidate: " + apiErrorMessage(response.body()));
        }
        return extractTextFromResponse(response.body());
    }

    /**
     * Reduces a Gemini error body to the human-readable message.
     *
     * <p>
     * Raw bodies are large JSON documents that overflow the {@code error_message}
     * column of the
     * transcript table, which would turn a transcription failure into a database
     * error.
     */
    private String apiErrorMessage(String body) {
        String text = body;
        if (body != null && !body.isBlank()) {
            try {
                JsonNode error = objectMapper.readTree(body).path("error");
                String message = error.path("message").asText("");
                String status = error.path("status").asText("");
                if (!message.isBlank()) {
                    text = status.isBlank() ? message : status + ": " + message;
                }
            } catch (Exception ignored) {
                // Not JSON — fall back to the raw body
            }
        }
        if (text == null || text.isBlank()) {
            return "no response body";
        }
        text = text.trim();
        return text.length() > 800 ? text.substring(0, 800) + "\u2026" : text;
    }

    /**
     * Uploads a recording through the resumable Files API and blocks until Gemini
     * reports ACTIVE.
     */
    private String uploadFile(Path audioPath, String mimeType) throws Exception {
        long size = Files.size(audioPath);
        if (size == 0L) {
            throw new IllegalStateException("Audio file is empty: " + audioPath);
        }

        Map<String, Object> metadata = Map.of("file", Map.of(
                "display_name", audioPath.getFileName().toString()));

        HttpRequest start = HttpRequest.newBuilder()
                .uri(URI.create("https://generativelanguage.googleapis.com/upload/v1beta/files?key=" + apiKey.trim()))
                .header("X-Goog-Upload-Protocol", "resumable")
                .header("X-Goog-Upload-Command", "start")
                .header("X-Goog-Upload-Header-Content-Length", Long.toString(size))
                .header("X-Goog-Upload-Header-Content-Type", mimeType)
                .header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(60))
                .POST(HttpRequest.BodyPublishers.ofString(
                        objectMapper.writeValueAsString(metadata), StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> startResponse = httpClient.send(start,
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        String uploadUrl = startResponse.headers().firstValue("x-goog-upload-url").orElse("");
        if (startResponse.statusCode() / 100 != 2 || uploadUrl.isBlank()) {
            throw new IllegalStateException("Gemini upload could not be started (HTTP "
                    + startResponse.statusCode() + "): " + startResponse.body());
        }

        // NB: do not set Content-Length here — java.net.http treats it as a restricted
        // header and
        // throws. BodyPublishers.ofFile() sets the correct length from the file itself.
        HttpRequest upload = HttpRequest.newBuilder()
                .uri(URI.create(uploadUrl))
                .header("X-Goog-Upload-Offset", "0")
                .header("X-Goog-Upload-Command", "upload, finalize")
                .timeout(Duration.ofMinutes(30))
                .POST(HttpRequest.BodyPublishers.ofFile(audioPath))
                .build();

        HttpResponse<String> uploadResponse = httpClient.send(upload,
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (uploadResponse.statusCode() / 100 != 2) {
            throw new IllegalStateException("Gemini upload failed (HTTP "
                    + uploadResponse.statusCode() + "): " + uploadResponse.body());
        }

        JsonNode file = objectMapper.readTree(uploadResponse.body()).path("file");
        String name = file.path("name").asText("");
        String uri = file.path("uri").asText("");
        if (name.isBlank() || uri.isBlank()) {
            throw new IllegalStateException("Gemini upload returned no file reference: " + uploadResponse.body());
        }
        log.info("GeminiService: uploaded {} ({} bytes, {}) as {}", audioPath.getFileName(), size, mimeType, name);

        return waitUntilActive(name);
    }

    private String waitUntilActive(String fileName) throws Exception {
        String state = "PROCESSING";
        String uri = "";
        for (int attempt = 0; attempt < 60; attempt++) {
            HttpRequest poll = HttpRequest.newBuilder()
                    .uri(URI.create(
                            "https://generativelanguage.googleapis.com/v1beta/" + fileName + "?key=" + apiKey.trim()))
                    .timeout(Duration.ofSeconds(30))
                    .GET()
                    .build();

            HttpResponse<String> response = httpClient.send(poll,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() / 100 != 2) {
                throw new IllegalStateException("Gemini file status check failed (HTTP "
                        + response.statusCode() + "): " + response.body());
            }

            JsonNode node = objectMapper.readTree(response.body());
            state = node.path("state").asText("PROCESSING");
            uri = node.path("uri").asText(uri);
            if ("ACTIVE".equals(state)) {
                return uri;
            }
            if ("FAILED".equals(state)) {
                throw new IllegalStateException("Gemini could not process the uploaded audio: " + response.body());
            }
            Thread.sleep(1000L);
        }
        throw new IllegalStateException("Gemini file did not become ACTIVE in time (state=" + state + ")");
    }

    private String detectAudioMimeType(Path audioPath) {
        String name = audioPath.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".wav"))
            return "audio/wav";
        if (name.endsWith(".mp3"))
            return "audio/mp3";
        if (name.endsWith(".aiff") || name.endsWith(".aif"))
            return "audio/aiff";
        if (name.endsWith(".aac"))
            return "audio/aac";
        if (name.endsWith(".ogg"))
            return "audio/ogg";
        if (name.endsWith(".flac"))
            return "audio/flac";
        if (name.endsWith(".webm"))
            return "video/webm";
        if (name.endsWith(".m4a") || name.endsWith(".mp4"))
            return "audio/mp4";
        return "audio/mp4";
    }

    private String transcriptionPrompt(String language) {
        String target = (language == null || language.isBlank()) ? "en" : language;
        return """
                You are a verbatim speech-to-text engine.
                Transcribe ALL speech in this recording, in the spoken language (BCP-47 \"%s\").
                Return ONLY a JSON object shaped exactly like:
                {"segments":[{"text":"spoken words","startMs":0,"endMs":1500}]}
                Rules:
                - startMs/endMs are milliseconds from the beginning of the audio.
                - Split into natural utterances of roughly 5-20 seconds each.
                - Transcribe verbatim. Do not summarise, paraphrase or translate.
                - Do not add commentary, speaker labels, markdown or extra keys.
                """.formatted(target);
    }
}
