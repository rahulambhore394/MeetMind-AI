package com.developer_rahul.meetmind_ai.feature.translation.presentation

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.developer_rahul.meetmind_ai.MeetMindApplication
import com.developer_rahul.meetmind_ai.core.media.speech.LiveSpeechProvider
import com.developer_rahul.meetmind_ai.core.media.tts.TextToSpeechManager
import com.developer_rahul.meetmind_ai.core.preferences.MeetMindPreferences
import com.developer_rahul.meetmind_ai.feature.translation.domain.model.Subtitle
import com.developer_rahul.meetmind_ai.feature.translation.domain.repository.LiveTranslationRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class LiveTranslationViewModel(
    private val translationRepository: LiveTranslationRepository,
    private val speechProvider: LiveSpeechProvider,
    private val textToSpeechManager: TextToSpeechManager,
    private val meetingId: Long
) : ViewModel() {

    private var activeMeetingId: Long = meetingId
    private val TAG = "LiveTranslationVM"
    private var currentUserName: String = ""
    private var isAudioMuted: Boolean = false

    private val _uiState = MutableStateFlow(LiveTranslationUiState())
    val uiState = _uiState.asStateFlow()

    private val _subtitles = MutableStateFlow<List<Subtitle>>(emptyList())
    val subtitles = _subtitles.asStateFlow()

    private var speechJob: Job? = null
    private var autoTranscriptionStarted = false
    private var microphoneReady = false
    private var useInCallAudioCapture = false

    init {
        seedRecognitionLanguage()
        observeSubtitles()
        viewModelScope.launch {
            speechProvider.isVoiceDetected.collect { detected ->
                _uiState.update { it.copy(isVoiceDetected = detected) }
            }
        }
    }

    /** "Primary Recognition Language" in Settings drives the recognizer locale. */
    private fun seedRecognitionLanguage() {
        val configured = MeetMindPreferences.getInstance(MeetMindApplication.instance)
            .transcriptionLanguage.value
        _uiState.update { it.copy(sourceLanguage = LiveSpeechProvider.toBcp47(configured)) }
    }

    /**
     * Called once camera/mic permissions are granted. Honours "Auto-Enable Live
     * Subtitles" from Settings, and never overrides a manual opt-out.
     */
    fun onMeetingAudioReady() {
        microphoneReady = true
        maybeAutoStartTranscription()
    }

    private fun maybeAutoStartTranscription() {
        if (autoTranscriptionStarted || !microphoneReady || activeMeetingId <= 0L) return
        autoTranscriptionStarted = true
        if (_uiState.value.subtitlesEnabled) return
        val autoEnabled = MeetMindPreferences.getInstance(MeetMindApplication.instance)
            .autoTranscription.value
        if (!autoEnabled) return
        toggleSubtitles(true)
    }

    fun setCurrentUserName(name: String) {
        currentUserName = name
    }

    fun onAudioMuteChanged(isMuted: Boolean) {
        if (isAudioMuted == isMuted) return
        isAudioMuted = isMuted
        if (isMuted) {
            stopLiveTranscription()
        } else if (_uiState.value.subtitlesEnabled) {
            startLiveTranscription()
        }
    }

    fun updateMeetingId(newMeetingId: Long) {
        if (newMeetingId > 0L && activeMeetingId != newMeetingId) {
            val oldId = activeMeetingId
            val currentLang = _uiState.value.selectedTargetLanguage
            if (_uiState.value.subtitlesEnabled) {
                translationRepository.unsubscribeFromSubtitles(oldId, currentLang)
            }
            activeMeetingId = newMeetingId
            if (_uiState.value.subtitlesEnabled) {
                translationRepository.subscribeToSubtitles(activeMeetingId, currentLang)
                viewModelScope.launch {
                    translationRepository.setLanguagePreference(activeMeetingId, currentLang)
                }
            }
            maybeAutoStartTranscription()
        }
    }

    private fun observeSubtitles() {
        viewModelScope.launch {
            translationRepository.subtitles.collect { subtitle ->
                if (subtitle.meetingId == activeMeetingId) {
                    _subtitles.update { current ->
                        val speakerName = currentUserName.ifBlank { "You" }
                        // Deduplicate if we already displayed an optimistic local entry for this original text
                        val filtered = current.filterNot {
                            (it.speaker == "You" || it.speaker.equals(speakerName, ignoreCase = true)) &&
                                it.originalText.equals(subtitle.originalText, ignoreCase = true)
                        }
                        val newList = filtered + subtitle
                        if (newList.size > 4) newList.takeLast(4) else newList
                    }
                    if (_uiState.value.audioTranslationEnabled) {
                        val isSelf = subtitle.speaker.equals("You", ignoreCase = true) ||
                                (currentUserName.isNotBlank() && subtitle.speaker.equals(currentUserName, ignoreCase = true))
                        if (!isSelf) {
                            textToSpeechManager.speak(subtitle.translatedText, subtitle.targetLanguage)
                        }
                    }

                    // Auto-fade older subtitles after 7 seconds of inactivity
                    launch {
                        delay(7000)
                        _subtitles.update { current ->
                            val cutoff = System.currentTimeMillis() - 7000
                            current.filter { it.timestamp > cutoff }
                        }
                    }
                }
            }
        }
    }

    fun toggleSubtitles(enabled: Boolean) {
        _uiState.update { it.copy(subtitlesEnabled = enabled, error = null) }
        if (enabled) {
            startLiveTranscription()
            translationRepository.subscribeToSubtitles(activeMeetingId, _uiState.value.selectedTargetLanguage)
            viewModelScope.launch {
                translationRepository.setLanguagePreference(activeMeetingId, _uiState.value.selectedTargetLanguage)
            }
        } else {
            stopLiveTranscription()
            translationRepository.unsubscribeFromSubtitles(activeMeetingId, _uiState.value.selectedTargetLanguage)
            _subtitles.value = emptyList()
            textToSpeechManager.stop()
        }
    }

    fun toggleAudioTranslation(enabled: Boolean) {
        _uiState.update { it.copy(audioTranslationEnabled = enabled) }
        if (!enabled) {
            textToSpeechManager.stop()
        }
    }

    fun setSourceLanguage(languageCode: String) {
        if (_uiState.value.sourceLanguage == languageCode) return
        _uiState.update { it.copy(sourceLanguage = languageCode, error = null) }
        if (_uiState.value.subtitlesEnabled) {
            startLiveTranscription()
        }
    }

    fun setTargetLanguage(languageCode: String) {
        val oldLang = _uiState.value.selectedTargetLanguage
        translationRepository.unsubscribeFromSubtitles(activeMeetingId, oldLang)

        _uiState.update {
            it.copy(
                selectedTargetLanguage = languageCode,
                subtitlesEnabled = true,
                audioTranslationEnabled = true,
                error = null
            )
        }
        translationRepository.subscribeToSubtitles(activeMeetingId, languageCode)
        startLiveTranscription()

        viewModelScope.launch {
            translationRepository.setLanguagePreference(activeMeetingId, languageCode)
        }
    }

    fun startLiveTranscription() {
        if (isAudioMuted) {
            Log.d(TAG, "Mic is muted; not starting speech recognition")
            return
        }
        speechJob?.cancel()
        speechJob = viewModelScope.launch {
            Log.d(TAG, "Starting continuous live speech recognition in ${_uiState.value.sourceLanguage} (inCallAudio=$useInCallAudioCapture)")
            var consecutiveErrors = 0
            while (isActive && _uiState.value.subtitlesEnabled && !isAudioMuted) {
                if (useInCallAudioCapture) {
                    try {
                        speechProvider.startAudioChunkCapture().collect { wavBytes ->
                            if (!isActive || !_uiState.value.subtitlesEnabled || isAudioMuted) return@collect
                            val speakerName = currentUserName.ifBlank { "You" }
                            _uiState.update { it.copy(currentOriginalText = "Listening...", error = null) }
                            translationRepository.sendLiveAudio(
                                meetingId = activeMeetingId,
                                wavBytes = wavBytes,
                                sourceLanguage = _uiState.value.sourceLanguage,
                                speaker = speakerName,
                                targetLanguage = _uiState.value.selectedTargetLanguage
                            )
                            _uiState.update { it.copy(currentOriginalText = "") }
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "In-call AudioRecord capture error: ${e.message}")
                        delay(1000L)
                    }
                    continue
                }

                try {
                    speechProvider.startListening(_uiState.value.sourceLanguage).collect { result ->
                        when (result) {
                            is LiveSpeechProvider.SpeechResult.Final -> {
                                consecutiveErrors = 0
                                val spoken = result.text.trim()
                                if (spoken.isNotEmpty()) {
                                    val speakerName = currentUserName.ifBlank { "You" }
                                    Log.d(TAG, "Spoken speech final ($speakerName): '$spoken'")
                                    val optimisticSubtitle = Subtitle(
                                        id = System.currentTimeMillis(),
                                        meetingId = activeMeetingId,
                                        speaker = speakerName,
                                        originalText = spoken,
                                        translatedText = spoken,
                                        sourceLanguage = _uiState.value.sourceLanguage,
                                        targetLanguage = _uiState.value.selectedTargetLanguage,
                                        timestamp = System.currentTimeMillis()
                                    )
                                    _subtitles.update { current ->
                                        val newList = current + optimisticSubtitle
                                        if (newList.size > 4) newList.takeLast(4) else newList
                                    }

                                    translationRepository.sendLiveSpeech(
                                        meetingId = activeMeetingId,
                                        text = spoken,
                                        sourceLanguage = _uiState.value.sourceLanguage,
                                        speaker = speakerName,
                                        targetLanguage = _uiState.value.selectedTargetLanguage
                                    )
                                }
                                _uiState.update { it.copy(currentOriginalText = "", error = null) }
                            }
                            is LiveSpeechProvider.SpeechResult.Partial -> {
                                consecutiveErrors = 0
                                _uiState.update { it.copy(currentOriginalText = result.text) }
                            }
                            is LiveSpeechProvider.SpeechResult.Error -> {
                                Log.d(TAG, "Speech recognition event: ${result.message} (transient=${result.isTransient})")
                                consecutiveErrors++
                                if (result.isTransient) {
                                    Log.i(TAG, "Switching to in-process AudioRecord capture for live call audio")
                                    useInCallAudioCapture = true
                                } else {
                                    _uiState.update { it.copy(error = result.message) }
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Exception during speech collection: ${e.message}")
                    consecutiveErrors++
                }

                // Debounce between speech sessions, backing off smoothly if consecutive errors occur
                if (_uiState.value.subtitlesEnabled && isActive && !isAudioMuted && !useInCallAudioCapture) {
                    val backoff = when {
                        consecutiveErrors > 5 -> 2500L
                        consecutiveErrors > 2 -> 1000L
                        else -> 350L
                    }
                    delay(backoff)
                }
            }
        }
    }

    fun stopLiveTranscription() {
        speechJob?.cancel()
        speechJob = null
        _uiState.update { it.copy(currentOriginalText = "") }
    }

    override fun onCleared() {
        super.onCleared()
        stopLiveTranscription()
        textToSpeechManager.stop()
        translationRepository.unsubscribeFromSubtitles(activeMeetingId, _uiState.value.selectedTargetLanguage)
    }
}

data class LiveTranslationUiState(
    val subtitlesEnabled: Boolean = false,
    val audioTranslationEnabled: Boolean = true,
    val sourceLanguage: String = "en-US",
    val selectedTargetLanguage: String = "mr",
    val currentOriginalText: String = "",
    val isVoiceDetected: Boolean = false,
    val error: String? = null
) {
    val activeLanguageBadge: String
        get() {
            val src = sourceLanguage.take(2).uppercase()
            val tgt = selectedTargetLanguage.take(2).uppercase()
            return "$src ➔ $tgt"
        }
}
