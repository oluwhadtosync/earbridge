package com.tosin.earbridge.data.local

import android.content.Context
import android.os.Build
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "earbridge_settings")

data class UserSettings(
    val defaultSrcLang: String = "fr",
    val defaultTgtLang: String = "en",
    val speechRate: Float = 1.0f,
    val captionOnlyMode: Boolean = false,
    val keepScreenOn: Boolean = true,
    val routingPolicyOverride: String? = null, // null / "remote" means use Remote Config. Otherwise "prefer_device" or "prefer_cloud"
    val pauseOnEarbuds: Boolean = false,
    val enhancedMic: Boolean = true,
    val continuousRecognition: Boolean = true,
    val enhancedMicSupported: Boolean = true,
    val biasingStrings: List<String> = emptyList(),
    val privacyGuardEnabled: Boolean = true,
    val onboardingCompleted: Boolean = false
)

class UserPreferencesRepository(private val context: Context) {
    private val keySrcLang = stringPreferencesKey("default_src_lang")
    private val keyTgtLang = stringPreferencesKey("default_tgt_lang")
    private val keySpeechRate = floatPreferencesKey("speech_rate")
    private val keyCaptionOnly = booleanPreferencesKey("caption_only")
    private val keyKeepScreenOn = booleanPreferencesKey("keep_screen_on")
    private val keyRoutingPolicy = stringPreferencesKey("routing_policy_override")
    private val keyPauseOnEarbuds = booleanPreferencesKey("pause_on_earbuds")
    private val keyEnhancedMic = booleanPreferencesKey("enhanced_mic")
    private val keyContinuousRecognition = booleanPreferencesKey("continuous_recognition")
    private val keyEnhancedMicSupported = booleanPreferencesKey("enhanced_mic_supported")
    private val keyBiasingStrings = stringPreferencesKey("biasing_strings")
    private val keyPrivacyGuard = booleanPreferencesKey("privacy_guard_enabled")
    private val keyOnboardingDone = booleanPreferencesKey("onboarding_completed")

    val settingsFlow: Flow<UserSettings> = context.dataStore.data.map { prefs ->
        val rawRouting = prefs[keyRoutingPolicy]
        val effectiveRouting = if (rawRouting.isNullOrBlank() || rawRouting == "remote" || rawRouting == "smart") {
            null
        } else {
            rawRouting
        }

        val rawBiasing = prefs[keyBiasingStrings] ?: ""
        val biasingList = if (rawBiasing.isNotBlank()) {
            rawBiasing.split(",").map { it.trim() }.filter { it.isNotBlank() }
        } else {
            emptyList()
        }

        UserSettings(
            defaultSrcLang = prefs[keySrcLang] ?: "fr",
            defaultTgtLang = prefs[keyTgtLang] ?: "en",
            speechRate = prefs[keySpeechRate] ?: 1.0f,
            captionOnlyMode = prefs[keyCaptionOnly] ?: false,
            keepScreenOn = prefs[keyKeepScreenOn] ?: true,
            routingPolicyOverride = effectiveRouting,
            pauseOnEarbuds = prefs[keyPauseOnEarbuds] ?: false,
            enhancedMic = prefs[keyEnhancedMic] ?: true,
            continuousRecognition = prefs[keyContinuousRecognition] ?: true,
            enhancedMicSupported = prefs[keyEnhancedMicSupported] ?: true,
            biasingStrings = biasingList,
            privacyGuardEnabled = prefs[keyPrivacyGuard] ?: true,
            onboardingCompleted = prefs[keyOnboardingDone] ?: false
        )
    }

    suspend fun updateDefaultLangs(src: String, tgt: String) {
        context.dataStore.edit { prefs ->
            prefs[keySrcLang] = src
            prefs[keyTgtLang] = tgt
        }
    }

    suspend fun updateSpeechRate(rate: Float) {
        context.dataStore.edit { prefs ->
            prefs[keySpeechRate] = rate
        }
    }

    suspend fun updateCaptionOnly(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[keyCaptionOnly] = enabled
        }
    }

    suspend fun updateKeepScreenOn(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[keyKeepScreenOn] = enabled
        }
    }

    suspend fun updateRoutingPolicyOverride(policy: String?) {
        context.dataStore.edit { prefs ->
            if (policy.isNullOrBlank() || policy == "remote" || policy == "smart") {
                prefs.remove(keyRoutingPolicy)
            } else {
                prefs[keyRoutingPolicy] = policy
            }
        }
    }

    suspend fun updatePauseOnEarbuds(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[keyPauseOnEarbuds] = enabled
        }
    }

    suspend fun updateEnhancedMic(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[keyEnhancedMic] = enabled
        }
    }

    suspend fun updateContinuousRecognition(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[keyContinuousRecognition] = enabled
        }
    }

    suspend fun updateEnhancedMicSupported(supported: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[keyEnhancedMicSupported] = supported
        }
    }

    suspend fun clearEnhancedMicSupported() {
        context.dataStore.edit { prefs ->
            prefs.remove(keyEnhancedMicSupported)
        }
    }

    suspend fun updateBiasingStrings(strings: List<String>) {
        context.dataStore.edit { prefs ->
            prefs[keyBiasingStrings] = strings.joinToString(",")
        }
    }

    suspend fun updatePrivacyGuard(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[keyPrivacyGuard] = enabled
        }
    }

    suspend fun markOnboardingCompleted() {
        context.dataStore.edit { prefs ->
            prefs[keyOnboardingDone] = true
        }
    }
}
