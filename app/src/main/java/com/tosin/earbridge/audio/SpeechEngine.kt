package com.tosin.earbridge.audio

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.content.ContextCompat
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
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min

class SpeechEngine(private val context: Context) {
    private val tag = "SpeechEngine"
    private val scope = CoroutineScope(Dispatchers.Main.immediate + Job())

    private var speechRecognizer: SpeechRecognizer? = null
    private var currentLanguageCode: String = "fr"
    private var isUsingOnDeviceRecognizer = false
    private var hasRetriedWithCloudForFatal = false
    private var downloadTriggeredLanguages = mutableSetOf<String>()

    @Volatile
    private var isListeningEnabled = false

    @Volatile
    private var isPausedForPlayback = false

    private val generationCounter = AtomicLong(0)
    private var currentActiveGeneration = 0L

    private var consecutiveTransientFailures = 0
    private var restartJob: Job? = null

    private val _partialText = MutableStateFlow("")
    val partialText: StateFlow<String> = _partialText.asStateFlow()

    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _finalUtterance = MutableSharedFlow<String>(extraBufferCapacity = 10)
    val finalUtterance: SharedFlow<String> = _finalUtterance.asSharedFlow()

    private val _engineStatus = MutableStateFlow("Idle")
    val engineStatus: StateFlow<String> = _engineStatus.asStateFlow()

    private val _lastError = MutableStateFlow<SpeechError?>(null)
    val lastError: StateFlow<SpeechError?> = _lastError.asStateFlow()

    fun startListening(languageCode: String) {
        scope.launch(Dispatchers.Main.immediate) {
            currentLanguageCode = languageCode
            isListeningEnabled = true
            isPausedForPlayback = false
            hasRetriedWithCloudForFatal = false
            consecutiveTransientFailures = 0
            _lastError.value = null
            _isListening.value = true
            _partialText.value = ""

            // Start foreground service to keep listening alive
            try {
                EarBridgeListeningService.start(context)
            } catch (e: Exception) {
                Log.w(tag, "Failed to start EarBridgeListeningService: ${e.message}")
            }

            evaluateAndStartRecognizer()
        }
    }

    fun stopListening() {
        scope.launch(Dispatchers.Main.immediate) {
            isListeningEnabled = false
            isPausedForPlayback = false
            _isListening.value = false
            _partialText.value = ""
            _engineStatus.value = "Stopped"
            restartJob?.cancel()
            generationCounter.incrementAndGet()

            try {
                speechRecognizer?.stopListening()
                speechRecognizer?.cancel()
                speechRecognizer?.destroy()
                speechRecognizer = null
            } catch (e: Exception) {
                Log.w(tag, "Error stopping recognizer: ${e.message}")
            }

            try {
                EarBridgeListeningService.stop(context)
            } catch (e: Exception) {
                Log.w(tag, "Failed to stop EarBridgeListeningService: ${e.message}")
            }
        }
    }

    fun retryListening() {
        startListening(currentLanguageCode)
    }

    fun pauseForPlayback() {
        if (!isListeningEnabled) return
        isPausedForPlayback = true
        scope.launch(Dispatchers.Main.immediate) {
            _engineStatus.value = "Paused (speaking)"
            restartJob?.cancel()
            try {
                speechRecognizer?.cancel()
            } catch (e: Exception) {
                Log.w(tag, "Error pausing for playback: ${e.message}")
            }
        }
    }

    fun resumeAfterPlayback() {
        if (!isListeningEnabled) return
        isPausedForPlayback = false
        scope.launch(Dispatchers.Main.immediate) {
            if (isListeningEnabled && !isPausedForPlayback) {
                _engineStatus.value = "Resuming..."
                startListeningSession()
            }
        }
    }

    private fun evaluateAndStartRecognizer() {
        val bcp47 = SpeechEngineUtils.toBcp47(currentLanguageCode)
        val isStandardAvailable = SpeechRecognizer.isRecognitionAvailable(context)

        // API 33+: Check on-device recognition support
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val checkIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, bcp47)
            }

            val tempRecognizer = speechRecognizer ?: try {
                SpeechRecognizer.createSpeechRecognizer(context)
            } catch (e: Exception) {
                null
            }

            if (tempRecognizer != null) {
                val executor = ContextCompat.getMainExecutor(context)
                tempRecognizer.checkRecognitionSupport(
                    checkIntent,
                    executor,
                    object : RecognitionSupportCallback {
                        override fun onSupportResult(recognitionSupport: RecognitionSupport) {
                            val installed = recognitionSupport.installedOnDeviceLanguages
                            val supported = recognitionSupport.supportedOnDeviceLanguages

                            val isInstalled = installed.any { it.equals(bcp47, ignoreCase = true) || it.startsWith(currentLanguageCode, ignoreCase = true) }
                            val isSupported = supported.any { it.equals(bcp47, ignoreCase = true) || it.startsWith(currentLanguageCode, ignoreCase = true) }

                            if (isInstalled && !hasRetriedWithCloudForFatal) {
                                isUsingOnDeviceRecognizer = true
                            } else {
                                isUsingOnDeviceRecognizer = false
                                if (isSupported && !downloadTriggeredLanguages.contains(bcp47)) {
                                    downloadTriggeredLanguages.add(bcp47)
                                    try {
                                        tempRecognizer.triggerModelDownload(checkIntent)
                                        Log.i(tag, "Triggered model download for $bcp47")
                                    } catch (e: Exception) {
                                        Log.w(tag, "Trigger model download warning: ${e.message}")
                                    }
                                }
                            }
                            recreateRecognizerAndStart()
                        }

                        override fun onError(errorCode: Int) {
                            isUsingOnDeviceRecognizer = false
                            recreateRecognizerAndStart()
                        }
                    }
                )
                return
            }
        }

        if (!isStandardAvailable) {
            _engineStatus.value = "Recognition unavailable"
            _lastError.value = SpeechError(
                message = "Speech recognition is not available on this phone. Please install Google Speech Recognition.",
                errorCode = -1,
                canOpenSettings = true,
                isFatal = true
            )
            stopListening()
            return
        }

        isUsingOnDeviceRecognizer = false
        recreateRecognizerAndStart()
    }

    private fun recreateRecognizerAndStart() {
        if (!isListeningEnabled || isPausedForPlayback) return

        try {
            speechRecognizer?.destroy()
        } catch (_: Exception) {}

        speechRecognizer = if (isUsingOnDeviceRecognizer && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            } catch (e: Exception) {
                isUsingOnDeviceRecognizer = false
                SpeechRecognizer.createSpeechRecognizer(context)
            }
        } else {
            SpeechRecognizer.createSpeechRecognizer(context)
        }

        currentActiveGeneration = generationCounter.incrementAndGet()
        speechRecognizer?.setRecognitionListener(createListener(currentActiveGeneration))
        startListeningSession()
    }

    private fun startListeningSession() {
        if (!isListeningEnabled || isPausedForPlayback) return

        val recognizer = speechRecognizer ?: return
        val bcp47 = SpeechEngineUtils.toBcp47(currentLanguageCode)

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, bcp47)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, bcp47)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra("android.speech.extras.SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS", 1500L)
            putExtra("android.speech.extras.SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS", 1500L)
            if (isUsingOnDeviceRecognizer) {
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            }
        }

        try {
            recognizer.startListening(intent)
            val engineType = if (isUsingOnDeviceRecognizer) "on-device" else "cloud"
            _engineStatus.value = "Ready for speech ($bcp47 · $engineType)"
        } catch (e: Exception) {
            Log.e(tag, "startListening exception: ${e.message}")
            handleFailure(SpeechRecognizer.ERROR_CLIENT, bcp47)
        }
    }

    private fun createListener(generation: Long): RecognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            if (generation != currentActiveGeneration) return
            _engineStatus.value = "Ready for speech"
        }

        override fun onBeginningOfSpeech() {
            if (generation != currentActiveGeneration) return
            consecutiveTransientFailures = 0
            _lastError.value = null
            _engineStatus.value = "Hearing speech…"
        }

        override fun onRmsChanged(rmsdB: Float) {}

        override fun onBufferReceived(buffer: ByteArray?) {}

        override fun onEndOfSpeech() {
            if (generation != currentActiveGeneration) return
            _engineStatus.value = "Processing speech…"
        }

        override fun onError(error: Int) {
            if (generation != currentActiveGeneration) return
            val bcp47 = SpeechEngineUtils.toBcp47(currentLanguageCode)
            Log.w(tag, "Speech recognition error: $error on generation $generation")
            handleFailure(error, bcp47)
        }

        override fun onResults(results: Bundle?) {
            if (generation != currentActiveGeneration) return
            consecutiveTransientFailures = 0
            _lastError.value = null

            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val recognizedText = matches?.firstOrNull()?.trim() ?: ""

            if (recognizedText.isNotBlank()) {
                Log.i(tag, "Recognized final utterance: $recognizedText")
                _partialText.value = ""
                _finalUtterance.tryEmit(recognizedText)
            }

            // Continuous loop: seamlessly restart listening on the existing instance
            if (isListeningEnabled && !isPausedForPlayback) {
                restartJob?.cancel()
                restartJob = scope.launch(Dispatchers.Main.immediate) {
                    delay(150)
                    startListeningSession()
                }
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            if (generation != currentActiveGeneration) return
            val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val partial = matches?.firstOrNull()?.trim() ?: ""
            if (partial.isNotBlank()) {
                _partialText.value = partial
                _engineStatus.value = "Hearing speech…"
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun handleFailure(errorCode: Int, languageTag: String) {
        val category = SpeechEngineUtils.classifyError(errorCode)
        val speechError = SpeechEngineUtils.getFriendlyErrorMessage(errorCode, languageTag)

        when (category) {
            SpeechEngineUtils.ErrorCategory.BENIGN -> {
                // Restart quietly without incrementing failure counter or alarming user
                if (isListeningEnabled && !isPausedForPlayback) {
                    _engineStatus.value = "Ready for speech"
                    restartJob?.cancel()
                    restartJob = scope.launch(Dispatchers.Main.immediate) {
                        delay(250)
                        startListeningSession()
                    }
                }
            }

            SpeechEngineUtils.ErrorCategory.TRANSIENT -> {
                consecutiveTransientFailures++
                _engineStatus.value = "Reconnecting (${consecutiveTransientFailures}/5)…"

                if (consecutiveTransientFailures >= 5) {
                    val finalError = SpeechError(
                        message = "Speech recognition stopped after repeated connection issues (${speechError.message}). Tap Retry to continue.",
                        errorCode = errorCode,
                        canOpenSettings = false,
                        isFatal = true
                    )
                    _lastError.value = finalError
                    _engineStatus.value = "Error: Connection issue"
                    stopListening()
                    return
                }

                val backoffMs = min(500L * (1L shl (consecutiveTransientFailures - 1)), 8000L)
                restartJob?.cancel()
                restartJob = scope.launch(Dispatchers.Main.immediate) {
                    delay(backoffMs)
                    if (isListeningEnabled && !isPausedForPlayback) {
                        startListeningSession()
                    }
                }
            }

            SpeechEngineUtils.ErrorCategory.FATAL -> {
                // If on-device recognizer failed with a fatal error, retry ONCE with normal cloud recognizer
                if (isUsingOnDeviceRecognizer && !hasRetriedWithCloudForFatal) {
                    Log.i(tag, "Fatal error on on-device recognizer ($errorCode). Falling back to normal recognizer once...")
                    hasRetriedWithCloudForFatal = true
                    isUsingOnDeviceRecognizer = false
                    recreateRecognizerAndStart()
                    return
                }

                _lastError.value = speechError
                _engineStatus.value = "Error ($errorCode)"
                stopListening()
            }
        }
    }

    fun destroy() {
        stopListening()
    }
}
