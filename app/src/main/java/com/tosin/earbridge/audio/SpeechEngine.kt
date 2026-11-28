package com.tosin.earbridge.audio

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale

class SpeechEngine(private val context: Context) {
    private val tag = "SpeechEngine"
    private val scope = CoroutineScope(Dispatchers.Main + Job())

    private var speechRecognizer: SpeechRecognizer? = null
    private var currentLanguageCode: String = "fr"
    private var isListeningEnabled = false
    private var isPausedForPlayback = false
    private var restartJob: Job? = null

    private val _partialText = MutableStateFlow("")
    val partialText: StateFlow<String> = _partialText.asStateFlow()

    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _finalUtterance = MutableSharedFlow<String>(extraBufferCapacity = 10)
    val finalUtterance: SharedFlow<String> = _finalUtterance.asSharedFlow()

    private val _engineStatus = MutableStateFlow("Idle")
    val engineStatus: StateFlow<String> = _engineStatus.asStateFlow()

    fun startListening(languageCode: String) {
        currentLanguageCode = languageCode
        isListeningEnabled = true
        isPausedForPlayback = false
        _isListening.value = true
        restartRecognizer()
    }

    fun stopListening() {
        isListeningEnabled = false
        isPausedForPlayback = false
        _isListening.value = false
        _partialText.value = ""
        _engineStatus.value = "Stopped"
        restartJob?.cancel()
        try {
            speechRecognizer?.stopListening()
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
            speechRecognizer = null
        } catch (e: Exception) {
            Log.w(tag, "Error stopping recognizer: ${e.message}")
        }
    }

    fun pauseForPlayback() {
        if (!isListeningEnabled) return
        isPausedForPlayback = true
        _engineStatus.value = "Paused (Speaker Speaking)"
        try {
            speechRecognizer?.stopListening()
            speechRecognizer?.cancel()
        } catch (e: Exception) {
            Log.w(tag, "Error pausing for playback: ${e.message}")
        }
    }

    fun resumeAfterPlayback() {
        if (!isListeningEnabled) return
        isPausedForPlayback = false
        restartRecognizer()
    }

    private fun restartRecognizer() {
        if (!isListeningEnabled || isPausedForPlayback) return

        restartJob?.cancel()
        restartJob = scope.launch {
            try {
                speechRecognizer?.destroy()
                speechRecognizer = null

                // Check API 31+ on-device recognizer support
                val recognizer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
                ) {
                    SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                } else {
                    SpeechRecognizer.createSpeechRecognizer(context)
                }

                speechRecognizer = recognizer
                recognizer.setRecognitionListener(createListener())

                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, currentLanguageCode)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, currentLanguageCode)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                }

                recognizer.startListening(intent)
                _engineStatus.value = "Listening ($currentLanguageCode)"
            } catch (e: Exception) {
                Log.w(tag, "Failed to start speech recognition: ${e.message}")
                _engineStatus.value = "Error: ${e.message}"
                delay(1000)
                if (isListeningEnabled && !isPausedForPlayback) {
                    restartRecognizer()
                }
            }
        }
    }

    private fun createListener(): RecognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            _engineStatus.value = "Ready for speech"
        }

        override fun onBeginningOfSpeech() {
            _engineStatus.value = "Hearing speech..."
        }

        override fun onRmsChanged(rmsdB: Float) {}

        override fun onBufferReceived(buffer: ByteArray?) {}

        override fun onEndOfSpeech() {
            _engineStatus.value = "Processing speech..."
        }

        override fun onError(error: Int) {
            val errorMsg = when (error) {
                SpeechRecognizer.ERROR_AUDIO -> "Audio recording error"
                SpeechRecognizer.ERROR_CLIENT -> "Client side error"
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Permissions missing"
                SpeechRecognizer.ERROR_NETWORK -> "Network error"
                SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Network timeout"
                SpeechRecognizer.ERROR_NO_MATCH -> "No speech match"
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Recognizer busy"
                SpeechRecognizer.ERROR_SERVER -> "Server error"
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Speech timeout"
                else -> "Speech error $error"
            }
            Log.d(tag, "SpeechRecognizer error: $errorMsg ($error)")

            // For recoverable errors, auto-restart continuous listening
            if (isListeningEnabled && !isPausedForPlayback) {
                val delayTime = if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 800L else 300L
                scope.launch {
                    delay(delayTime)
                    restartRecognizer()
                }
            }
        }

        override fun onResults(results: Bundle?) {
            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val recognizedText = matches?.firstOrNull()?.trim() ?: ""

            if (recognizedText.isNotBlank()) {
                Log.i(tag, "Recognized final speech: $recognizedText")
                _partialText.value = ""
                _finalUtterance.tryEmit(recognizedText)
            }

            // Continuous listening loop: restart recognition for the next sentence
            if (isListeningEnabled && !isPausedForPlayback) {
                scope.launch {
                    delay(200)
                    restartRecognizer()
                }
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val partial = matches?.firstOrNull()?.trim() ?: ""
            if (partial.isNotBlank()) {
                _partialText.value = partial
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    fun destroy() {
        stopListening()
    }
}
