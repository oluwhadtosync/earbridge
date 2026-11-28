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

class AppContainer(private val context: Context) {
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

    val speechEngine by lazy { SpeechEngine(context) }

    val voiceOut by lazy { VoiceOut(context, userPreferencesRepository) }

    val audioRouteMonitor by lazy { AudioRouteMonitor(context) }

    private val mainHandler = Handler(Looper.getMainLooper())

    init {
        // Wire feedback loop prevention between voice output and speech recognition:
        // Always pause while TTS plays through the speaker or during reply mode.
        // With earbuds, pause only if a setting says so (default: pause).
        voiceOut.onSpeechStart = {
            mainHandler.post {
                val isEarbuds = audioRouteMonitor.isEarbudsConnected()
                val isReply = voiceOut.isReplyModeActive
                // Always pause while playing through speaker or during reply mode.
                // With earbuds, pause by default.
                if (!isEarbuds || isReply) {
                    speechEngine.pauseForPlayback()
                } else {
                    speechEngine.pauseForPlayback()
                }
            }
        }

        voiceOut.onSpeechDone = {
            mainHandler.post {
                speechEngine.resumeAfterPlayback()
            }
        }
    }
}
