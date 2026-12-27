package com.developer_rahul.meetmind_ai.feature.translation.data.repository

import com.developer_rahul.meetmind_ai.core.network.websocket.MeetingWebSocketManager
import com.developer_rahul.meetmind_ai.feature.translation.data.remote.dto.LiveTranslationDto
import com.developer_rahul.meetmind_ai.feature.translation.domain.model.Subtitle
import com.developer_rahul.meetmind_ai.feature.translation.domain.repository.LiveTranslationRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

import com.developer_rahul.meetmind_ai.feature.translation.data.remote.TranslationApiService
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody

class RealLiveTranslationRepository(
    private val apiService: TranslationApiService,
    private val webSocketManager: MeetingWebSocketManager,
    private val liveKitMediaManager: com.developer_rahul.meetmind_ai.core.webrtc.sfu.LiveKitMediaManager? = null
) : LiveTranslationRepository {

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val _subtitles = MutableSharedFlow<Subtitle>(replay = 1, extraBufferCapacity = 64)
    override val subtitles: SharedFlow<Subtitle> = _subtitles.asSharedFlow()

    init {
        scope.launch {
            webSocketManager.translations.collect { dto ->
                _subtitles.emit(dto.toDomain())
            }
        }

        if (liveKitMediaManager != null) {
            scope.launch {
                liveKitMediaManager.dataMessages.collect { (_, data) ->
                    try {
                        val jsonStr = String(data, Charsets.UTF_8)
                        val json = org.json.JSONObject(jsonStr)
                        if (json.optString("type") == "TRANSLATION") {
                            val sub = Subtitle(
                                id = json.optLong("id", System.currentTimeMillis()),
                                meetingId = json.optLong("meetingId"),
                                speaker = json.optString("speaker", "Speaker"),
                                originalText = json.optString("sourceText"),
                                translatedText = json.optString("translatedText"),
                                sourceLanguage = json.optString("sourceLanguage", "en"),
                                targetLanguage = json.optString("targetLanguage", "en"),
                                timestamp = json.optLong("timestamp", System.currentTimeMillis())
                            )
                            _subtitles.emit(sub)
                        }
                    } catch (_: Exception) {
                        // Ignore non-translation data messages
                    }
                }
            }
        }
    }

    override suspend fun getTranslations(meetingId: Long, targetLanguage: String?): List<Subtitle> {
        return try {
            val dtoList = apiService.getTranslations(meetingId, targetLanguage)
            dtoList.map { it.toDomain() }
        } catch (e: Exception) {
            emptyList()
        }
    }

    override suspend fun setLanguagePreference(meetingId: Long, targetLanguage: String) {
        try {
            apiService.setLanguagePreference(meetingId, mapOf("targetLanguage" to targetLanguage))
        } catch (_: Exception) {}
        webSocketManager.sendLanguagePreference(meetingId, targetLanguage)
    }

    override suspend fun sendLiveSpeech(
        meetingId: Long,
        text: String,
        sourceLanguage: String,
        speaker: String?,
        targetLanguage: String?
    ) {
        if (webSocketManager.isConnected()) {
            webSocketManager.sendTranslationRequest(meetingId, text, sourceLanguage, targetLanguage, speaker)
        } else {
            try {
                val results = apiService.translateLive(
                    meetingId,
                    com.developer_rahul.meetmind_ai.feature.translation.data.remote.dto.LiveTranslateRequestDto(
                        sourceText = text,
                        sourceLanguage = sourceLanguage,
                        targetLanguage = targetLanguage ?: "en",
                        timestamp = System.currentTimeMillis(),
                        speaker = speaker ?: "Speaker"
                    )
                )
                results.firstOrNull {
                    targetLanguage.isNullOrBlank() || it.targetLanguage.equals(targetLanguage, ignoreCase = true)
                }?.let { _subtitles.emit(it.toDomain()) }
            } catch (_: Exception) {
                webSocketManager.sendTranslationRequest(meetingId, text, sourceLanguage, targetLanguage, speaker)
            }
        }
        if (liveKitMediaManager != null) {
            try {
                val json = org.json.JSONObject().apply {
                    put("type", "SPEECH_TRANSCRIPT")
                    put("meetingId", meetingId)
                    put("text", text)
                    put("sourceLanguage", sourceLanguage)
                    put("speaker", speaker)
                }
                liveKitMediaManager.publishData(json.toString().toByteArray(Charsets.UTF_8), reliable = false)
            } catch (_: Exception) {}
        }
    }

    override suspend fun sendLiveAudio(
        meetingId: Long,
        wavBytes: ByteArray,
        sourceLanguage: String,
        speaker: String?,
        targetLanguage: String?
    ) {
        if (meetingId <= 0L || wavBytes.isEmpty()) return
        try {
            val audioBody = wavBytes.toRequestBody("audio/wav".toMediaType())
            val audioPart = MultipartBody.Part.createFormData("audio", "speech.wav", audioBody)
            val textPlain = "text/plain".toMediaType()
            val results = apiService.translateLiveAudio(
                meetingId = meetingId,
                audio = audioPart,
                sourceLanguage = sourceLanguage.toRequestBody(textPlain),
                targetLanguage = targetLanguage?.takeIf { it.isNotBlank() }?.toRequestBody(textPlain),
                speaker = speaker?.takeIf { it.isNotBlank() }?.toRequestBody(textPlain),
                timestamp = System.currentTimeMillis().toString().toRequestBody(textPlain)
            )
            if (!webSocketManager.isConnected()) {
                results.firstOrNull {
                    targetLanguage.isNullOrBlank() || it.targetLanguage.equals(targetLanguage, ignoreCase = true)
                }?.let { _subtitles.emit(it.toDomain()) }
            }
        } catch (_: Exception) {
        }
    }

    override fun subscribeToSubtitles(meetingId: Long, targetLanguage: String) {
        webSocketManager.subscribeToTranslation(meetingId, targetLanguage)
    }

    override fun unsubscribeFromSubtitles(meetingId: Long, targetLanguage: String) {
        webSocketManager.unsubscribeFromTranslation(meetingId, targetLanguage)
    }

    private fun LiveTranslationDto.toDomain(): Subtitle {
        return Subtitle(
            id = id,
            meetingId = meetingId,
            speaker = speaker ?: "Unknown",
            originalText = sourceText,
            translatedText = translatedText,
            sourceLanguage = sourceLanguage,
            targetLanguage = targetLanguage,
            timestamp = timestamp
        )
    }
}
