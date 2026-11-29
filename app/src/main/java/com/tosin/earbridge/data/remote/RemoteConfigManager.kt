package com.tosin.earbridge.data.remote

import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import com.google.firebase.remoteconfig.remoteConfig
import com.google.firebase.remoteconfig.remoteConfigSettings
import com.tosin.earbridge.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await

data class RemoteConfigValues(
    val cloudModelName: String = "gemini-3.1-flash-lite",
    val onDeviceValidatedLangs: List<String> = listOf("en", "fr", "es", "de", "pt", "ko", "zh", "hi", "ar"),
    val routingPolicy: String = "smart", // smart, prefer_device, prefer_cloud
    val promptTemplate: String = "You are a live speech interpreter and translator.\nTask:\n1. Contextually repair any obvious speech recognition transcription errors in the input SPEECH using recent context.\n2. If the input SPEECH is background noise, gibberish, an accidental fragment, or not a real coherent utterance, output EXACTLY the token <SKIP> and nothing else.\n3. Otherwise, translate the repaired speech from {SRC} to {TGT}.\nRules: Output ONLY the translation (or <SKIP>). No quotes, no explanations, no notes, no markdown. Keep names, numbers, and amounts intact. Keep the phrasing natural and spoken. If already in {TGT}, output the text unchanged.\nRecent context (for meaning only, do not translate): {CONTEXT}\nSPEECH: {TEXT}",
    val maxContextLines: Int = 2
)

class RemoteConfigManager {
    private val tag = "RemoteConfigManager"
    private val remoteConfig: FirebaseRemoteConfig = Firebase.remoteConfig

    private val _configValues = MutableStateFlow(RemoteConfigValues())
    val configValues: StateFlow<RemoteConfigValues> = _configValues.asStateFlow()

    init {
        try {
            val configSettings = remoteConfigSettings {
                minimumFetchIntervalInSeconds = 0 // Immediate for hackathon testing
            }
            remoteConfig.setConfigSettingsAsync(configSettings)
            remoteConfig.setDefaultsAsync(R.xml.remote_config_defaults)
            readCurrentValues()
        } catch (e: Exception) {
            Log.w(tag, "Remote Config init defaults warning: ${e.message}")
        }
    }

    suspend fun fetchAndActivate(): Boolean {
        return try {
            val activated = remoteConfig.fetchAndActivate().await()
            readCurrentValues()
            Log.i(tag, "Remote Config fetched & activated. Cloud model: ${_configValues.value.cloudModelName}")
            activated
        } catch (e: Exception) {
            Log.w(tag, "Remote Config fetch failed (using local defaults): ${e.message}")
            readCurrentValues()
            false
        }
    }

    private fun readCurrentValues() {
        val model = remoteConfig.getString("cloud_model_name").ifBlank { "gemini-3.1-flash-lite" }
        val langsRaw = remoteConfig.getString("on_device_validated_langs").ifBlank { "en,fr,es,de,pt" }
        val langs = langsRaw.split(",").map { it.trim().lowercase() }.filter { it.isNotBlank() }
        val policy = remoteConfig.getString("routing_policy").ifBlank { "smart" }
        val template = remoteConfig.getString("translation_prompt_template").ifBlank {
            "You are a live speech interpreter and translator.\nTask:\n1. Contextually repair any obvious speech recognition transcription errors in the input SPEECH using recent context.\n2. If the input SPEECH is background noise, gibberish, an accidental fragment, or not a real coherent utterance, output EXACTLY the token <SKIP> and nothing else.\n3. Otherwise, translate the repaired speech from {SRC} to {TGT}.\nRules: Output ONLY the translation (or <SKIP>). No quotes, no explanations, no notes, no markdown. Keep names, numbers, and amounts intact. Keep the phrasing natural and spoken. If already in {TGT}, output the text unchanged.\nRecent context (for meaning only, do not translate): {CONTEXT}\nSPEECH: {TEXT}"
        }
        val maxContext = remoteConfig.getLong("max_context_lines").toInt().coerceIn(0, 5)

        _configValues.value = RemoteConfigValues(
            cloudModelName = model,
            onDeviceValidatedLangs = if (langs.isNotEmpty()) langs else listOf("en", "fr", "es", "de", "pt"),
            routingPolicy = policy,
            promptTemplate = template,
            maxContextLines = if (maxContext > 0) maxContext else 2
        )
    }
}
