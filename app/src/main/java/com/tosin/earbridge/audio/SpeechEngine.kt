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
import com.tosin.earbridge.data.local.UserPreferencesRepository
import com.tosin.earbridge.data.model.MessageDirection
import com.tosin.earbridge.data.model.Utterance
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min

class SpeechEngine(
    private val context: Context,
    private val userPreferencesRepository: UserPreferencesRepository? = null
) {
    private val tag = "SpeechEngine"
    private val scope = CoroutineScope(Dispatchers.Main.immediate + Job())

    companion object {
        // Cache on-device recognition support once per language per app run
        val onDeviceSupportCache = ConcurrentHashMap<String, Boolean>()
    }

    private var speechRecognizer: SpeechRecognizer? = null
    private var currentLanguageCode: String = "fr"
    private var currentDirection: MessageDirection = MessageDirection.LISTEN
    private var isUsingOnDeviceRecognizer = false
    private var hasRetriedWithCloudForFatal = false
    private var downloadTriggeredLanguages = mutableSetOf<String>()
    private var useSegmentedSession = false

    @Volatile
    private var isListeningEnabled = false

    @Volatile
    private var isPausedForPlayback = false

    @Volatile
    private var isOneShot = false

    private val generationCounter = AtomicLong(0)
    private var currentActiveGeneration = 0L

    private var consecutiveTransientFailures = 0
    private var restartJob: Job? = null
    private var oneShotTimeoutJob: Job? = null

    private var cachedBiasingStrings: List<String> = emptyList()
    private var isEnhancedMicEnabled = false
    private var enhancedMicRejectedByRecognizer = false
    private var cleanMicSource: CleanMicSource? = null

    private val _partialText = MutableStateFlow("")
    val partialText: StateFlow<String> = _partialText.asStateFlow()

    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _finalUtterance = MutableSharedFlow<Utterance>(extraBufferCapacity = 10)
    val finalUtterance: SharedFlow<Utterance> = _finalUtterance.asSharedFlow()

    private val _snackbarNotice = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val snackbarNotice: SharedFlow<String> = _snackbarNotice.asSharedFlow()

    private val _engineStatus = MutableStateFlow("Idle")
    val engineStatus: StateFlow<String> = _engineStatus.asStateFlow()

    private val _lastError = MutableStateFlow<SpeechError?>(null)
    val lastError: StateFlow<SpeechError?> = _lastError.asStateFlow()

    init {
        if (userPreferencesRepository != null) {
            scope.launch {
                userPreferencesRepository.settingsFlow.collect { settings ->
                    cachedBiasingStrings = settings.biasingStrings
                    isEnhancedMicEnabled = settings.enhancedMic
                    useSegmentedSession = settings.continuousRecognition
                }
            }
        }
    }

    fun startListening(
        languageCode: String,
        direction: MessageDirection = MessageDirection.LISTEN,
        isOneShot: Boolean = false,
        timeoutMs: Long? = null
    ) {
        _engineStatus.value = "Starting…"
        scope.launch(Dispatchers.Main.immediate) {
            val wasListening = isListeningEnabled && speechRecognizer != null
            val oldLang = currentLanguageCode
            currentLanguageCode = languageCode
            currentDirection = direction
            this@SpeechEngine.isOneShot = isOneShot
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

            oneShotTimeoutJob?.cancel()
            if (isOneShot && timeoutMs != null && timeoutMs > 0) {
                oneShotTimeoutJob = scope.launch(Dispatchers.Main.immediate) {
                    delay(timeoutMs)
                    if (this@SpeechEngine.isOneShot && isListeningEnabled) {
                        Log.i(tag, "One-shot listening timeout reached (${timeoutMs}ms)")
                        stopListening()
                    }
                }
            }

            if (wasListening && oldLang != languageCode) {
                switchLanguageWhileListening(languageCode)
            } else {
                evaluateAndStartRecognizer()
            }
        }
    }

    private fun switchLanguageWhileListening(newLanguageCode: String) {
        val bcp47 = SpeechEngineUtils.toBcp47(newLanguageCode)
        val targetIsOnDevice = onDeviceSupportCache[bcp47] == true && !hasRetriedWithCloudForFatal

        if (targetIsOnDevice == isUsingOnDeviceRecognizer && speechRecognizer != null) {
            // Recognizer type did not change: reuse instance!
            try {
                speechRecognizer?.cancel()
            } catch (e: Exception) {
                Log.w(tag, "Cancel on switch language warning: ${e.message}")
            }
            startListeningSession()
        } else {
            // Recognizer type changed: re-evaluate and create corresponding recognizer
            evaluateAndStartRecognizer()
        }
    }

    fun stopListening() {
        if (!isListeningEnabled && speechRecognizer == null) {
            return
        }
        scope.launch(Dispatchers.Main.immediate) {
            if (!isListeningEnabled && speechRecognizer == null) return@launch
            isListeningEnabled = false
            isPausedForPlayback = false
            isOneShot = false
            _isListening.value = false
            _partialText.value = ""
            _engineStatus.value = "Stopped"
            restartJob?.cancel()
            oneShotTimeoutJob?.cancel()
            generationCounter.incrementAndGet()

            try {
                speechRecognizer?.stopListening()
                speechRecognizer?.cancel()
                speechRecognizer?.destroy()
                speechRecognizer = null
            } catch (e: Exception) {
                Log.w(tag, "Error stopping recognizer: ${e.message}")
            }

            cleanMicSource?.stop()
            cleanMicSource = null

            try {
                context.stopService(Intent(context, EarBridgeListeningService::class.java))
            } catch (e: Exception) {
                Log.w(tag, "Failed to stop EarBridgeListeningService: ${e.message}")
            }
        }
    }

    fun retryListening() {
        startListening(currentLanguageCode, currentDirection, isOneShot)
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

        // If we already tested on-device support for this language during this app run, use cache
        val cachedSupport = onDeviceSupportCache[bcp47]
        if (cachedSupport != null) {
            isUsingOnDeviceRecognizer = cachedSupport && !hasRetriedWithCloudForFatal
            recreateRecognizerAndStart()
            return
        }

        // API 33+: Check on-device recognition support using a dedicated check recognizer
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val checkRecognizer = try {
                SpeechRecognizer.createSpeechRecognizer(context)
            } catch (e: Exception) {
                null
            }

            if (checkRecognizer != null) {
                var callbackReceived = false
                val timeoutJob = scope.launch(Dispatchers.Main.immediate) {
                    delay(1500)
                    if (!callbackReceived) {
                        callbackReceived = true
                        try { checkRecognizer.destroy() } catch (_: Exception) {}
                        delay(250)
                        onDeviceSupportCache[bcp47] = false
                        isUsingOnDeviceRecognizer = false
                        if (isListeningEnabled) {
                            recreateRecognizerAndStart()
                        }
                    }
                }

                val checkIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, bcp47)
                }

                val executor = ContextCompat.getMainExecutor(context)
                checkRecognizer.checkRecognitionSupport(
                    checkIntent,
                    executor,
                    object : RecognitionSupportCallback {
                        override fun onSupportResult(recognitionSupport: RecognitionSupport) {
                            if (callbackReceived) return
                            callbackReceived = true
                            timeoutJob.cancel()

                            scope.launch(Dispatchers.Main.immediate) {
                                val installed = recognitionSupport.installedOnDeviceLanguages
                                val supported = recognitionSupport.supportedOnDeviceLanguages

                                val isInstalled = installed.any {
                                    it.equals(bcp47, ignoreCase = true) || it.startsWith(currentLanguageCode, ignoreCase = true)
                                }
                                val isSupported = supported.any {
                                    it.equals(bcp47, ignoreCase = true) || it.startsWith(currentLanguageCode, ignoreCase = true)
                                }

                                if (isSupported && !isInstalled && !downloadTriggeredLanguages.contains(bcp47)) {
                                    downloadTriggeredLanguages.add(bcp47)
                                    delay(300)
                                    try {
                                        checkRecognizer.triggerModelDownload(checkIntent)
                                        Log.i(tag, "Triggered model download on checkRecognizer for $bcp47")
                                    } catch (e: Exception) {
                                        Log.w(tag, "Trigger model download warning: ${e.message}")
                                    }
                                }

                                try { checkRecognizer.destroy() } catch (_: Exception) {}
                                delay(250)

                                val installedResult = isInstalled && !hasRetriedWithCloudForFatal
                                onDeviceSupportCache[bcp47] = installedResult
                                isUsingOnDeviceRecognizer = installedResult
                                if (isListeningEnabled) {
                                    recreateRecognizerAndStart()
                                }
                            }
                        }

                        override fun onError(errorCode: Int) {
                            if (callbackReceived) return
                            callbackReceived = true
                            timeoutJob.cancel()

                            scope.launch(Dispatchers.Main.immediate) {
                                try { checkRecognizer.destroy() } catch (_: Exception) {}
                                delay(250)

                                onDeviceSupportCache[bcp47] = false
                                isUsingOnDeviceRecognizer = false
                                if (isListeningEnabled) {
                                    recreateRecognizerAndStart()
                                }
                            }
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

        onDeviceSupportCache[bcp47] = false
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

        cleanMicSource?.stop()
        cleanMicSource = null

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

            // On API 33+, try segmented session to reduce restart beeps
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && useSegmentedSession && !isOneShot) {
                putExtra("android.speech.extra.SEGMENTED_SESSION", true)
            }

            // On API 33+, pass biasing strings from user preferences
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && cachedBiasingStrings.isNotEmpty()) {
                putStringArrayListExtra("android.speech.extra.BIASING_STRINGS", ArrayList(cachedBiasingStrings))
            }

            // Cleaner audio input pipe on API 33+
            if (isEnhancedMicEnabled && !enhancedMicRejectedByRecognizer && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                try {
                    val mic = CleanMicSource(context)
                    val pfd = mic.start()
                    if (pfd != null) {
                        cleanMicSource = mic
                        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pfd)
                        putExtra("android.speech.extra.AUDIO_SOURCE_CHANNEL_COUNT", 1)
                        putExtra("android.speech.extra.AUDIO_SOURCE_ENCODING", android.media.AudioFormat.ENCODING_PCM_16BIT)
                        putExtra("android.speech.extra.AUDIO_SOURCE_SAMPLING_RATE", 16000)
                        Log.i(tag, "CleanMicSource audio pipe attached to recognizer intent")
                    }
                } catch (e: Exception) {
                    Log.w(tag, "CleanMicSource attachment error: ${e.message}")
                }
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
            consecutiveTransientFailures = 0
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
            handleResultsBundle(results, isSegment = false)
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

        override fun onSegmentResults(segmentResults: Bundle) {
            if (generation != currentActiveGeneration) return
            handleResultsBundle(segmentResults, isSegment = true)
        }

        override fun onEndOfSegmentedSession() {
            if (generation != currentActiveGeneration) return
            if (isListeningEnabled && !isPausedForPlayback && !isOneShot) {
                startListeningSession()
            }
        }
    }

    private fun handleResultsBundle(results: Bundle?, isSegment: Boolean) {
        consecutiveTransientFailures = 0
        _lastError.value = null

        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        val recognizedText = matches?.firstOrNull()?.trim() ?: ""

        val confidences = results?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
        val confidence = confidences?.firstOrNull()

        if (recognizedText.isNotBlank()) {
            if (SpeechEngineUtils.shouldDropUtterance(recognizedText, confidence)) {
                Log.d(tag, "Dropped utterance: '$recognizedText' (confidence=$confidence)")
                val prevStatus = _engineStatus.value
                _engineStatus.value = "Ignored low-confidence: '$recognizedText'"
                scope.launch {
                    delay(2000)
                    if (_engineStatus.value == "Ignored low-confidence: '$recognizedText'") {
                        _engineStatus.value = if (isListeningEnabled) "Ready for speech" else prevStatus
                    }
                }
            } else {
                Log.i(tag, "Accepted final utterance: $recognizedText")
                _partialText.value = ""
                _finalUtterance.tryEmit(
                    Utterance(
                        text = recognizedText,
                        langCode = currentLanguageCode,
                        direction = currentDirection
                    )
                )

                if (isOneShot) {
                    stopListening()
                    return
                }
            }
        }

        // Restart loop if not a segmented stream and continuous listening is still active
        if (!isSegment && isListeningEnabled && !isPausedForPlayback && !isOneShot) {
            restartJob?.cancel()
            restartJob = scope.launch(Dispatchers.Main.immediate) {
                delay(150)
                startListeningSession()
            }
        }
    }

    private fun handleFailure(errorCode: Int, languageTag: String) {
        // If cleanMicSource rejected or failed, turn off flag, show notice, and recreate recognizer
        if (cleanMicSource != null || (isEnhancedMicEnabled && !enhancedMicRejectedByRecognizer)) {
            Log.w(tag, "CleanMicSource error/rejection ($errorCode). Falling back to normal mic.")
            enhancedMicRejectedByRecognizer = true
            isEnhancedMicEnabled = false
            cleanMicSource?.stop()
            cleanMicSource = null
            if (userPreferencesRepository != null) {
                scope.launch {
                    userPreferencesRepository.updateEnhancedMic(false)
                }
            }
            _snackbarNotice.tryEmit("Noise-reduction mic not supported on this phone — using normal mic")
            if (isListeningEnabled && !isPausedForPlayback) {
                recreateRecognizerAndStart()
                return
            }
        }

        // If segmented session caused an error on this device, turn off flag and recreate recognizer
        if (useSegmentedSession) {
            Log.w(tag, "Continuous recognition (segmented session) failed ($errorCode). Disabling and recreating recognizer.")
            useSegmentedSession = false
            if (userPreferencesRepository != null) {
                scope.launch {
                    userPreferencesRepository.updateContinuousRecognition(false)
                }
            }
            if (isListeningEnabled && !isPausedForPlayback) {
                recreateRecognizerAndStart()
                return
            }
        }

        val category = SpeechEngineUtils.classifyError(errorCode)
        val speechError = SpeechEngineUtils.getFriendlyErrorMessage(errorCode, languageTag)

        when (category) {
            SpeechEngineUtils.ErrorCategory.BENIGN -> {
                // Restart quietly without incrementing failure counter or alarming user
                if (isListeningEnabled && !isPausedForPlayback && !isOneShot) {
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
                        // On ERROR_SERVER_DISCONNECTED (11), ERROR_CLIENT (5) or ERROR_RECOGNIZER_BUSY (8): never reuse instance
                        if (errorCode == 11 || errorCode == SpeechRecognizer.ERROR_CLIENT || errorCode == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) {
                            recreateRecognizerAndStart()
                        } else {
                            startListeningSession()
                        }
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
