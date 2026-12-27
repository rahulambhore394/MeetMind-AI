package com.developer_rahul.meetmind_ai.core.media.speech

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayList
import kotlin.math.sqrt

class LiveSpeechProvider(private val context: Context) {

    private val TAG = "LiveSpeechProvider"
    private val mainHandler = Handler(Looper.getMainLooper())
    private val _isVoiceDetected = MutableStateFlow(false)
    val isVoiceDetected: StateFlow<Boolean> = _isVoiceDetected.asStateFlow()

    fun startListening(language: String = "en-US"): Flow<SpeechResult> = callbackFlow {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            Log.e(TAG, "Speech recognition is not available on this device")
            trySend(SpeechResult.Error("Speech recognition not available on this device", isTransient = false))
            close()
            return@callbackFlow
        }

        val canonicalLang = canonicalizeLanguage(language)
        Log.d(TAG, "Initializing speech recognizer for canonical language: $canonicalLang (requested: $language)")

        var speechRecognizer: SpeechRecognizer? = null

        val recognizerIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, canonicalLang)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, canonicalLang)
            // Explicitly allow cloud-based online recognition so missing on-device voice models don't fail
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            // Multi-language recognition hints for modern Android
            putExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES", arrayOf("en-US", "mr-IN", "hi-IN"))
        }

        val listener = object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                Log.d(TAG, "onReadyForSpeech ($canonicalLang)")
            }

            override fun onBeginningOfSpeech() {
                Log.d(TAG, "onBeginningOfSpeech ($canonicalLang)")
                _isVoiceDetected.value = true
            }

            override fun onRmsChanged(rmsdB: Float) {
                if (rmsdB > 4.0f) {
                    _isVoiceDetected.value = true
                }
            }

            override fun onBufferReceived(buffer: ByteArray?) {}

            override fun onEndOfSpeech() {
                Log.d(TAG, "onEndOfSpeech ($canonicalLang)")
                _isVoiceDetected.value = false
            }

            override fun onError(error: Int) {
                val (message, isTransient) = when (error) {
                    SpeechRecognizer.ERROR_AUDIO -> "Audio recording busy" to true
                    SpeechRecognizer.ERROR_CLIENT -> "Client busy" to true
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission required" to false
                    SpeechRecognizer.ERROR_NETWORK -> "Network issue" to true
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Network timeout" to true
                    SpeechRecognizer.ERROR_NO_MATCH -> "No speech recognized" to true
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognizer busy" to true
                    SpeechRecognizer.ERROR_SERVER -> "Server error" to true
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Silence timeout" to true
                    13 -> "On-device voice model missing, using online engine" to true
                    14 -> "Voice engine connecting..." to true
                    else -> "Speech recognition retry ($error)" to true
                }
                Log.d(TAG, "onError: $message (code=$error, transient=$isTransient)")
                trySend(SpeechResult.Error(message, isTransient))
                close()
            }

            override fun onResults(results: Bundle?) {
                val matches: ArrayList<String>? = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                if (matches != null && matches.isNotEmpty() && matches[0].isNotBlank()) {
                    Log.d(TAG, "onResults ($canonicalLang): ${matches[0]}")
                    trySend(SpeechResult.Final(matches[0]))
                }
                close()
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val matches: ArrayList<String>? = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                if (matches != null && matches.isNotEmpty() && matches[0].isNotBlank()) {
                    trySend(SpeechResult.Partial(matches[0]))
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        }

        mainHandler.post {
            try {
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
                    setRecognitionListener(listener)
                    startListening(recognizerIntent)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to start speech recognizer: ${e.message}")
                trySend(SpeechResult.Error("Failed to initialize speech: ${e.message}", isTransient = true))
                close()
            }
        }

        awaitClose {
            mainHandler.post {
                try {
                    speechRecognizer?.stopListening()
                    speechRecognizer?.cancel()
                    speechRecognizer?.destroy()
                } catch (e: Exception) {
                    Log.w(TAG, "Error destroying speech recognizer: ${e.message}")
                }
                speechRecognizer = null
            }
        }
    }

    /**
     * In-process AudioRecord + VAD capture for when WebRTC/LiveKit holds the audio mode
     * and Android's external SpeechRecognizer receives silenced audio (ERROR_NO_MATCH).
     * Emits 16 kHz mono 16-bit WAV utterance clips (0.45s - 4.0s).
     */
    fun startAudioChunkCapture(): Flow<ByteArray> = flow {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            Log.w(TAG, "RECORD_AUDIO permission missing for AudioRecord fallback")
            return@flow
        }

        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(sampleRate / 2)

        val recorder = createAudioRecord(sampleRate, minBuf)
        if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
            Log.w(TAG, "Unable to initialize in-process AudioRecord")
            recorder?.release()
            return@flow
        }

        val frameSamples = sampleRate / 10 // 100 ms frames = 1600 samples = 3200 bytes
        val shortBuf = ShortArray(frameSamples)
        val pcmOut = ByteArrayOutputStream()
        var speaking = false
        var speechFrames = 0
        var silenceFrames = 0
        val rmsThreshold = 180.0

        try {
            recorder.startRecording()
            Log.d(TAG, "In-process AudioRecord VAD capture started (16kHz mono)")
            while (currentCoroutineContext().isActive) {
                val read = recorder.read(shortBuf, 0, frameSamples)
                if (read <= 0) continue

                var sumSq = 0.0
                for (i in 0 until read) {
                    val s = shortBuf[i].toDouble()
                    sumSq += s * s
                }
                val rms = sqrt(sumSq / read)
                _isVoiceDetected.value = rms >= rmsThreshold

                if (rms >= rmsThreshold) {
                    speaking = true
                    silenceFrames = 0
                    speechFrames++
                    appendPcmLe(pcmOut, shortBuf, read)
                } else if (speaking) {
                    silenceFrames++
                    appendPcmLe(pcmOut, shortBuf, read)
                }

                val totalFrames = speechFrames + silenceFrames
                val endBySilence = speaking && silenceFrames >= 7 // ~700ms pause
                val endByMaxLen = speaking && totalFrames >= 40  // 4.0s max chunk
                if (endBySilence || endByMaxLen) {
                    if (speechFrames >= 4) { // >= 400ms of actual speech
                        emit(wrapWav(pcmOut.toByteArray(), sampleRate))
                    }
                    pcmOut.reset()
                    speaking = false
                    speechFrames = 0
                    silenceFrames = 0
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "In-process AudioRecord capture stopped: ${e.message}")
        } finally {
            _isVoiceDetected.value = false
            try {
                recorder.stop()
            } catch (_: Exception) {}
            recorder.release()
            Log.d(TAG, "In-process AudioRecord VAD capture released")
        }
    }.flowOn(Dispatchers.IO)

    private fun createAudioRecord(sampleRate: Int, bufferBytes: Int): AudioRecord? {
        val sources = intArrayOf(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )
        for (src in sources) {
            try {
                val rec = AudioRecord(
                    src,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferBytes * 2
                )
                if (rec.state == AudioRecord.STATE_INITIALIZED) {
                    Log.d(TAG, "AudioRecord initialized with source=$src")
                    return rec
                }
                rec.release()
            } catch (_: Exception) {}
        }
        return null
    }

    private fun appendPcmLe(out: ByteArrayOutputStream, samples: ShortArray, count: Int) {
        val bytes = ByteArray(count * 2)
        for (i in 0 until count) {
            val v = samples[i].toInt()
            bytes[i * 2] = (v and 0xFF).toByte()
            bytes[i * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
        }
        out.write(bytes)
    }

    private fun wrapWav(pcm: ByteArray, sampleRate: Int): ByteArray {
        val totalDataLen = pcm.size + 36
        val byteRate = sampleRate * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(totalDataLen)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM chunk size
            putShort(1) // PCM format
            putShort(1) // Mono
            putInt(sampleRate)
            putInt(byteRate)
            putShort(2) // Block align
            putShort(16) // Bits per sample
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcm.size)
        }.array()
        return header + pcm
    }

    private fun canonicalizeLanguage(lang: String?): String = toBcp47(lang)

    companion object {
        /**
         * Resolves either a BCP-47 tag or the display name stored by
         * Settings > Transcription > Primary Recognition Language, so the recognizer
         * never receives "Hindi" and ends up with an invalid locale string.
         */
        fun toBcp47(lang: String?): String {
            if (lang == null || lang.isBlank()) return "en-US"
            val trimmed = lang.trim()
            if (trimmed.contains("-") || trimmed.contains("_")) {
                return trimmed.replace("_", "-")
            }
            return when (trimmed.lowercase()) {
                "english", "english (us)", "en" -> "en-US"
                "spanish", "es" -> "es-ES"
                "hindi", "hi" -> "hi-IN"
                "marathi", "mr" -> "mr-IN"
                "gujarati", "gu" -> "gu-IN"
                "french", "fr" -> "fr-FR"
                "german", "de" -> "de-DE"
                "japanese", "ja" -> "ja-JP"
                else -> "${trimmed.lowercase()}-${trimmed.uppercase()}"
            }
        }
    }

    sealed class SpeechResult {
        data class Partial(val text: String) : SpeechResult()
        data class Final(val text: String) : SpeechResult()
        data class Error(val message: String, val isTransient: Boolean = true) : SpeechResult()
    }
}
