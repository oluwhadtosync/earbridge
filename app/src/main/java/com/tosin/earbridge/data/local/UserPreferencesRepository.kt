package com.tosin.earbridge.data.local

import android.content.Context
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
    val pauseOnEarbuds: Boolean = true,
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
    private val keyOnboardingDone = booleanPreferencesKey("onboarding_completed")

    val settingsFlow: Flow<UserSettings> = context.dataStore.data.map { prefs ->
        val rawRouting = prefs[keyRoutingPolicy]
        val effectiveRouting = if (rawRouting.isNullOrBlank() || rawRouting == "remote" || rawRouting == "smart") {
            null
        } else {
            rawRouting
        }

        UserSettings(
            defaultSrcLang = prefs[keySrcLang] ?: "fr",
            defaultTgtLang = prefs[keyTgtLang] ?: "en",
            speechRate = prefs[keySpeechRate] ?: 1.0f,
            captionOnlyMode = prefs[keyCaptionOnly] ?: false,
            keepScreenOn = prefs[keyKeepScreenOn] ?: true,
            routingPolicyOverride = effectiveRouting,
            pauseOnEarbuds = prefs[keyPauseOnEarbuds] ?: true,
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

    suspend fun markOnboardingCompleted() {
        context.dataStore.edit { prefs ->
            prefs[keyOnboardingDone] = true
        }
    }
}
