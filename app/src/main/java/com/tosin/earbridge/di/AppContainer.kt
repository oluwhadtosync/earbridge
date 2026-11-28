package com.tosin.earbridge.di

import android.content.Context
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

    val voiceOut by lazy { VoiceOut(context) }

    val audioRouteMonitor by lazy { AudioRouteMonitor(context) }

    init {
        // Wire feedback loop prevention between voice output and speech recognition:
        // When TTS plays through speaker (Reply mode or no earbuds), pause recognition
        voiceOut.onSpeechStart = {
            if (!audioRouteMonitor.isEarbudsConnected() || voiceOut.isSpeaking.value) {
                speechEngine.pauseForPlayback()
            }
        }
        voiceOut.onSpeechDone = {
            speechEngine.resumeAfterPlayback()
        }
    }
}
