package com.tosin.earbridge.di

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.tosin.earbridge.ai.OnDeviceManager
import com.tosin.earbridge.ai.TranslationRouter
import com.tosin.earbridge.audio.AudioRouteMonitor
import com.tosin.earbridge.audio.SpeechEngine
import com.tosin.earbridge.audio.VoiceOut
import com.tosin.earbridge.data.local.UserPreferencesRepository
import com.tosin.earbridge.data.remote.FirestoreHistoryRepository
import com.tosin.earbridge.data.remote.RemoteConfigManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

interface SessionController {
    fun stopAndSaveSession()
}

class AppContainer(private val context: Context) {
    var sessionController: SessionController? = null

    val remoteConfigManager by lazy { RemoteConfigManager() }

    val historyRepository by lazy { FirestoreHistoryRepository() }

    val userPreferencesRepository by lazy { UserPreferencesRepository(context) }

    val onDeviceManager by lazy {
        OnDeviceManager(context) {
            remoteConfigManager.configValues.value.cloudModelName
        }
    }

    val translationRouter by lazy {
        TranslationRouter(context, remoteConfigManager, onDeviceManager)
    }

    val speechEngine by lazy { SpeechEngine(context, userPreferencesRepository) }

    val voiceOut by lazy {
        VoiceOut(
            context = context,
            userPreferencesRepository = userPreferencesRepository,
            speechEngine = speechEngine,
            audioRouteMonitor = audioRouteMonitor
        )
    }

    val audioRouteMonitor by lazy { AudioRouteMonitor(context) }

    val conversationMicSource by lazy { com.tosin.earbridge.audio.CleanMicSource(context) }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pauseOnEarbudsSetting = false

    init {
        CoroutineScope(Dispatchers.Main).launch {
            userPreferencesRepository.settingsFlow.collect { settings ->
                pauseOnEarbudsSetting = settings.pauseOnEarbuds
            }
        }

        // Wire feedback loop prevention between voice output and speech recognition:
        // Always pause while TTS plays through the speaker or during reply mode.
        // With earbuds, do NOT pause unless setting 'pauseOnEarbuds' is enabled (default false).
        voiceOut.onSpeechStart = {
            mainHandler.post {
                val isEarbuds = audioRouteMonitor.isEarbudsConnected()
                val isReply = voiceOut.isReplyModeActive
                val shouldPause = !isEarbuds || isReply || pauseOnEarbudsSetting
                if (shouldPause) {
                    speechEngine.pauseForPlayback()
                }
                conversationMicSource.setMuted(true)
            }
        }

        voiceOut.onSpeechDone = {
            mainHandler.post {
                speechEngine.resumeAfterPlayback()
                conversationMicSource.setMuted(false)
            }
        }
    }
}
