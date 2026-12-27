package com.meetmind.meetmind_backend.transcription;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.meetmind.meetmind_backend.ai.GeminiService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Cloud speech-to-text through Google Gemini's native audio understanding.
 *
 * <p>Selected with {@code transcription.provider=gemini} (the default). Preferred over the offline
 * Vosk provider because it needs no per-language model download and decodes m4a/mp4 recordings
 * without an extra codec, which is exactly what the Android client uploads.
 *
 * <p>Audio is sent to Gemini, so this provider requires network access and a configured API key
 * ({@code GEMINI_API_KEY}). When the key is absent the provider fails with an explicit
 * {@code GEMINI_KEY_MISSING} reason instead of silently producing an empty transcript.
 */
@Component
@ConditionalOnProperty(name = "transcription.provider", havingValue = "gemini")
public class GeminiTranscriptionProvider implements TranscriptionProvider {

    private static final Logger log = LoggerFactory.getLogger(GeminiTranscriptionProvider.class);

    private final GeminiService geminiService;
    private final ObjectMapper objectMapper;

    public GeminiTranscriptionProvider(GeminiService geminiService, ObjectMapper objectMapper) {
        this.geminiService = geminiService;
        this.objectMapper = objectMapper;
    }

    @Override
    public String providerName() {
        return "gemini";
    }

    @Override
    public boolean supportsLanguage(String language) {
        return language != null && !language.isBlank();
    }

    @Override
    public TranscriptionResult transcribe(Path audioPath, String language) throws TranscriptionException {
        if (!geminiService.isAvailable()) {
            throw new TranscriptionException("GEMINI_KEY_MISSING: no Gemini API key configured. "
                    + "Set GEMINI_API_KEY, or switch transcription.provider to vosk and download a model.");
        }

        try {
            String raw = geminiService.transcribeAudio(audioPath, language);
            return parse(raw);
        } catch (TranscriptionException e) {
            throw e;
        } catch (Exception e) {
            throw new TranscriptionException("Gemini transcription failed: " + e.getMessage(), e);
        }
    }

    private TranscriptionResult parse(String raw) throws TranscriptionException {
        if (raw == null || raw.isBlank()) {
            throw new TranscriptionException("NO_SPEECH_DETECTED: Gemini returned an empty response");
        }

        JsonNode root;
        try {
            root = objectMapper.readTree(stripCodeFences(raw));
        } catch (Exception e) {
            throw new TranscriptionException("Gemini returned malformed transcription JSON: " + raw, e);
        }

        // Accept either {"segments":[...]} or a bare array of segments.
        JsonNode segmentsNode = root.isArray() ? root : root.path("segments");
        if (segmentsNode == null || !segmentsNode.isArray() || segmentsNode.isEmpty()) {
            throw new TranscriptionException("NO_SPEECH_DETECTED: Gemini found no speech segments in the recording");
        }

        List<TranscriptionResult.SegmentData> segments = new ArrayList<>();
        long previousEnd = 0L;

        for (JsonNode node : segmentsNode) {
            String text = node.path("text").asText("").trim();
            if (text.isEmpty()) {
                continue;
            }

            long startMs = readMillis(node, "startMs", previousEnd);
            long endMs = readMillis(node, "endMs", startMs + 1000L);
            if (endMs < startMs) {
                endMs = startMs;
            }

            segments.add(new TranscriptionResult.SegmentData(text, startMs, endMs, null, null));
            previousEnd = endMs;
        }

        if (segments.isEmpty()) {
            throw new TranscriptionException("NO_SPEECH_DETECTED: Gemini returned only empty segments");
        }

        log.info("GeminiTranscriptionProvider: parsed {} segments", segments.size());
        return new TranscriptionResult(segments);
    }

    private long readMillis(JsonNode node, String field, long fallback) {
        JsonNode value = node.path(field);
        if (value.isNumber()) {
            return Math.max(0L, value.asLong());
        }
        if (value.isTextual()) {
            try {
                return Math.max(0L, Long.parseLong(value.asText().trim()));
            } catch (NumberFormatException ignored) {
                return Math.max(0L, fallback);
            }
        }
        return Math.max(0L, fallback);
    }

    private String stripCodeFences(String raw) {
        String cleaned = raw.trim();
        if (cleaned.startsWith("```")) {
            int firstBreak = cleaned.indexOf('\n');
            if (firstBreak > 0) {
                cleaned = cleaned.substring(firstBreak + 1);
            }
            int closing = cleaned.lastIndexOf("```");
            if (closing >= 0) {
                cleaned = cleaned.substring(0, closing);
            }
        }
        return cleaned.trim();
    }
}
