package com.tosin.earbridge.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.tosin.earbridge.data.local.UserPreferencesRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class VoiceOut(
    private val context: Context,
    private val userPreferencesRepository: UserPreferencesRepository? = null
) : TextToSpeech.OnInitListener {
    private val tag = "VoiceOut"
    private val scope = CoroutineScope(Dispatchers.Main)
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private var tts: TextToSpeech? = null
    private var isTtsInitialized = false

    private val _isVoiceReady = MutableStateFlow(false)
    val isVoiceReady: StateFlow<Boolean> = _isVoiceReady.asStateFlow()

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    private val _captionOnlyMode = MutableStateFlow(false)
    val captionOnlyMode: StateFlow<Boolean> = _captionOnlyMode.asStateFlow()

    private val _speechRate = MutableStateFlow(1.0f)
    val speechRate: StateFlow<Float> = _speechRate.asStateFlow()

    private val _lastNotice = MutableStateFlow<String?>(null)
    val lastNotice: StateFlow<String?> = _lastNotice.asStateFlow()

    @Volatile
    var isReplyModeActive: Boolean = false

    var onSpeechStart: (() -> Unit)? = null
    var onSpeechDone: (() -> Unit)? = null
    var onReplyPlaybackDone: (() -> Unit)? = null

    // Track active file syntheses
    private val synthCompletions = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    init {
        tts = TextToSpeech(context.applicationContext, this)

        // Apply saved preferences on startup
        if (userPreferencesRepository != null) {
            scope.launch {
                userPreferencesRepository.settingsFlow.collect { settings ->
                    setSpeechRate(settings.speechRate)
                    _captionOnlyMode.value = settings.captionOnlyMode
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            isTtsInitialized = true
            _isVoiceReady.value = true
            tts?.setSpeechRate(_speechRate.value)
            setupProgressListener()
            Log.i(tag, "TextToSpeech successfully initialized.")
        } else {
            Log.e(tag, "TextToSpeech initialization failed with status $status")
            _isVoiceReady.value = false
        }
    }

    private fun setupProgressListener() {
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                if (utteranceId?.startsWith("reply_synth_") == true) {
                    // Synthesis to file must NOT trigger onSpeechStart or change _isSpeaking
                    return
                }
                _isSpeaking.value = true
                onSpeechStart?.invoke()
            }

            override fun onDone(utteranceId: String?) {
                if (utteranceId?.startsWith("reply_synth_") == true) {
                    utteranceId.let { synthCompletions.remove(it)?.complete(true) }
                    // Synthesis to file must NOT trigger onSpeechDone or change _isSpeaking
                    return
                }
                val wasReply = isReplyModeActive
                isReplyModeActive = false
                _isSpeaking.value = false
                onSpeechDone?.invoke()
                if (wasReply) {
                    onReplyPlaybackDone?.invoke()
                }
            }

            override fun onError(utteranceId: String?) {
                if (utteranceId?.startsWith("reply_synth_") == true) {
                    utteranceId.let { synthCompletions.remove(it)?.complete(false) }
                    return
                }
                val wasReply = isReplyModeActive
                isReplyModeActive = false
                _isSpeaking.value = false
                onSpeechDone?.invoke()
                if (wasReply) {
                    onReplyPlaybackDone?.invoke()
                }
            }
        })
    }

    fun setSpeechRate(rate: Float) {
        val clamped = rate.coerceIn(0.5f, 2.0f)
        _speechRate.value = clamped
        tts?.setSpeechRate(clamped)
    }

    fun setCaptionOnly(enabled: Boolean) {
        _captionOnlyMode.value = enabled
        if (enabled) {
            stop()
        }
    }

    fun isLanguageAvailable(languageCode: String): Boolean {
        if (!isTtsInitialized || tts == null) return false
        val locale = getLocaleForCode(languageCode)
        val availability = tts?.isLanguageAvailable(locale) ?: TextToSpeech.LANG_NOT_SUPPORTED
        return availability >= TextToSpeech.LANG_AVAILABLE
    }

    /**
     * Speaks the translated sentence in Listen mode (Them -> Me).
     * Audio routes automatically to connected earbuds/headphones, or phone speaker if no earbuds.
     */
    fun speakListen(text: String, languageCode: String) {
        if (_captionOnlyMode.value) return
        if (!isTtsInitialized || tts == null) return

        val locale = getLocaleForCode(languageCode)
        val availability = tts?.isLanguageAvailable(locale) ?: TextToSpeech.LANG_NOT_SUPPORTED

        if (availability < TextToSpeech.LANG_AVAILABLE) {
            _lastNotice.value = "No voice for $languageCode on this phone. Showing captions."
            if (languageCode == "pcm") {
                tts?.language = Locale.ENGLISH
            } else {
                return
            }
        } else {
            tts?.language = locale
            _lastNotice.value = null
        }

        val utteranceId = UUID.randomUUID().toString()
        val params = Bundle().apply {
            putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
        }
        tts?.speak(text, TextToSpeech.QUEUE_ADD, params, utteranceId)
    }

    /**
     * Speaks the translated sentence in Reply mode (Me -> Them).
     * FORCED to play out loud through the phone's BUILT-IN SPEAKER,
     * using AudioAttributes.USAGE_MEDIA + CONTENT_TYPE_SPEECH.
     */
    fun speakReplyAloud(text: String, languageCode: String) {
        if (_captionOnlyMode.value) return
        if (!isTtsInitialized || tts == null) return

        val locale = getLocaleForCode(languageCode)
        val availability = tts?.isLanguageAvailable(locale) ?: TextToSpeech.LANG_NOT_SUPPORTED
        if (availability >= TextToSpeech.LANG_AVAILABLE) {
            tts?.language = locale
        } else {
            tts?.language = Locale.ENGLISH
        }

        scope.launch(Dispatchers.IO) {
            val utteranceId = "reply_synth_${UUID.randomUUID()}"
            val deferred = CompletableDeferred<Boolean>()
            synthCompletions[utteranceId] = deferred

            try {
                val tempAudioFile = File(context.cacheDir, "reply_${System.currentTimeMillis()}.wav")
                val synthParams = Bundle()

                val synthResult = tts?.synthesizeToFile(text, synthParams, tempAudioFile, utteranceId)
                if (synthResult == TextToSpeech.SUCCESS) {
                    val completed = withTimeoutOrNull(4000L) { deferred.await() } ?: false
                    if (completed && tempAudioFile.exists() && tempAudioFile.length() > 0) {
                        playThroughBuiltinSpeaker(tempAudioFile)
                    } else {
                        synthCompletions.remove(utteranceId)
                        playNormalSpeakerFallback(text)
                    }
                } else {
                    synthCompletions.remove(utteranceId)
                    playNormalSpeakerFallback(text)
                }
            } catch (e: Exception) {
                synthCompletions.remove(utteranceId)
                Log.e(tag, "Reply speak aloud error: ${e.message}", e)
                playNormalSpeakerFallback(text)
            }
        }
    }

    private fun playThroughBuiltinSpeaker(file: File) {
        scope.launch(Dispatchers.Main) {
            _isSpeaking.value = true
            isReplyModeActive = true
            onSpeechStart?.invoke()

            try {
                val mediaPlayer = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    setDataSource(file.absolutePath)
                    prepare()
                }

                // Force to BUILT-IN SPEAKER on API 23+
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && audioManager != null) {
                    val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                    val speaker = devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    if (speaker != null) {
                        mediaPlayer.setPreferredDevice(speaker)
                        Log.i(tag, "Successfully routed reply audio to TYPE_BUILTIN_SPEAKER")
                    }
                }

                mediaPlayer.setOnCompletionListener { mp ->
                    mp.release()
                    file.delete()
                    _isSpeaking.value = false
                    isReplyModeActive = false
                    onSpeechDone?.invoke()
                    onReplyPlaybackDone?.invoke()
                }

                mediaPlayer.setOnErrorListener { mp, _, _ ->
                    mp.release()
                    file.delete()
                    _isSpeaking.value = false
                    isReplyModeActive = false
                    onSpeechDone?.invoke()
                    onReplyPlaybackDone?.invoke()
                    true
                }

                mediaPlayer.start()
            } catch (e: Exception) {
                Log.w(tag, "MediaPlayer speaker playback error: ${e.message}")
                file.delete()
                _isSpeaking.value = false
                isReplyModeActive = false
                onSpeechDone?.invoke()
                onReplyPlaybackDone?.invoke()
            }
        }
    }

    private fun playNormalSpeakerFallback(text: String) {
        scope.launch(Dispatchers.Main) {
            isReplyModeActive = true
            val utteranceId = UUID.randomUUID().toString()
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        }
    }

    fun stop() {
        try {
            tts?.stop()
            _isSpeaking.value = false
            isReplyModeActive = false
        } catch (e: Exception) {
            Log.w(tag, "Error stopping TTS: ${e.message}")
        }
    }

    fun destroy() {
        stop()
        tts?.shutdown()
        tts = null
    }

    @Suppress("DEPRECATION")
    private fun getLocaleForCode(code: String): Locale = when (code.lowercase()) {
        "en" -> Locale.ENGLISH
        "fr" -> Locale.FRENCH
        "es" -> Locale("es", "ES")
        "pt" -> Locale("pt", "PT")
        "de" -> Locale.GERMAN
        "zh" -> Locale.CHINESE
        "hi" -> Locale("hi", "IN")
        "ko" -> Locale.KOREAN
        "ar" -> Locale("ar")
        "sw" -> Locale("sw", "KE")
        "yo" -> Locale("yo", "NG")
        "ha" -> Locale("ha", "NG")
        "ig" -> Locale("ig", "NG")
        "pcm" -> Locale("en", "NG")
        else -> Locale(code)
    }
}
