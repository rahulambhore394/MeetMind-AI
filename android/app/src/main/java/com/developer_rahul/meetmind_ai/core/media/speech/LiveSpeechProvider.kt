package com.developer_rahul.meetmind_ai.core.media.speech

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import java.util.ArrayList

class LiveSpeechProvider(private val context: Context) {

    private val TAG = "LiveSpeechProvider"
    private val mainHandler = Handler(Looper.getMainLooper())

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
            }

            override fun onRmsChanged(rmsdB: Float) {}

            override fun onBufferReceived(buffer: ByteArray?) {}

            override fun onEndOfSpeech() {
                Log.d(TAG, "onEndOfSpeech ($canonicalLang)")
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

    private fun canonicalizeLanguage(lang: String?): String {
        if (lang == null || lang.isBlank()) return "en-US"
        val trimmed = lang.trim()
        if (trimmed.contains("-") || trimmed.contains("_")) {
            return trimmed.replace("_", "-")
        }
        return when (trimmed.lowercase()) {
            "mr" -> "mr-IN"
            "hi" -> "hi-IN"
            "en" -> "en-US"
            "es" -> "es-ES"
            "gu" -> "gu-IN"
            "fr" -> "fr-FR"
            "de" -> "de-DE"
            "ja" -> "ja-JP"
            else -> "${trimmed.lowercase()}-${trimmed.uppercase()}"
        }
    }

    sealed class SpeechResult {
        data class Partial(val text: String) : SpeechResult()
        data class Final(val text: String) : SpeechResult()
        data class Error(val message: String, val isTransient: Boolean = true) : SpeechResult()
    }
}
