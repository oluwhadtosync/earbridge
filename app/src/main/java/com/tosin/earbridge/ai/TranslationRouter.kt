@file:OptIn(com.google.firebase.ai.type.PublicPreviewAPI::class)

package com.tosin.earbridge.ai

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.InferenceMode
import com.google.firebase.ai.InferenceSource
import com.google.firebase.ai.OnDeviceConfig
import com.google.firebase.ai.OnDeviceModelOption
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.GenerativeBackend
import com.tosin.earbridge.data.model.HybridSource
import com.tosin.earbridge.data.remote.RemoteConfigManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

data class TranslationResult(
    val translatedText: String,
    val source: HybridSource,
    val latencyMs: Long,
    val reason: String,
    val isOffline: Boolean,
    val error: String? = null
)

data class SessionTelemetry(
    val totalLines: Int = 0,
    val deviceLines: Int = 0,
    val cloudLines: Int = 0,
    val avgDeviceLatencyMs: Long = 0L,
    val avgCloudLatencyMs: Long = 0L
)

enum class SelectedModelType {
    DEVICE_FIRST,
    CLOUD_FIRST
}

data class RoutingDecision(
    val modelType: SelectedModelType,
    val reason: String
)

class TranslationRouter(
    private val context: Context,
    private val remoteConfigManager: RemoteConfigManager,
    private val onDeviceManager: OnDeviceManager
) {
    private val tag = "TranslationRouter"
    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val _telemetry = MutableStateFlow(SessionTelemetry())
    val telemetry: StateFlow<SessionTelemetry> = _telemetry.asStateFlow()

    private var quotaExceededSessionOverride = false

    private var deviceFirstModelCached: GenerativeModel? = null
    private var cloudFirstModelCached: GenerativeModel? = null
    private var cachedCloudModelName: String = ""

    companion object {
        internal fun decideRouting(
            isOnline: Boolean,
            policy: String?,
            srcLang: String,
            tgtLang: String,
            validatedLangs: List<String>,
            onDeviceStatus: String,
            quotaExceeded: Boolean
        ): RoutingDecision {
            if (!isOnline) {
                return RoutingDecision(SelectedModelType.DEVICE_FIRST, "smart: offline mode (Gemini Nano)")
            }

            if (quotaExceeded) {
                return RoutingDecision(SelectedModelType.CLOUD_FIRST, "smart: AICore battery quota reached → Cloud")
            }

            val p = policy?.lowercase()?.trim()
            when (p) {
                "prefer_device" -> return RoutingDecision(SelectedModelType.DEVICE_FIRST, "policy: user override prefer_device")
                "prefer_cloud" -> return RoutingDecision(SelectedModelType.CLOUD_FIRST, "policy: user override prefer_cloud")
                else -> {
                    val srcLower = srcLang.lowercase().trim()
                    val tgtLower = tgtLang.lowercase().trim()
                    val isPairValidated = validatedLangs.any { it.equals(srcLower, ignoreCase = true) } &&
                            validatedLangs.any { it.equals(tgtLower, ignoreCase = true) }

                    return if (isPairValidated && onDeviceStatus == "AVAILABLE") {
                        RoutingDecision(SelectedModelType.DEVICE_FIRST, "smart: validated pair ($srcLang ↔ $tgtLang · On-Device Nano)")
                    } else {
                        RoutingDecision(SelectedModelType.CLOUD_FIRST, "smart: multilingual cloud engine ($tgtLang)")
                    }
                }
            }
        }
    }

    private fun getModels(): Pair<GenerativeModel, GenerativeModel> {
        val cloudModel = remoteConfigManager.configValues.value.cloudModelName
        if (deviceFirstModelCached != null && cloudFirstModelCached != null && cachedCloudModelName == cloudModel) {
            return Pair(deviceFirstModelCached!!, cloudFirstModelCached!!)
        }

        val firebaseAi = Firebase.ai(
            backend = GenerativeBackend.googleAI(),
            useLimitedUseAppCheckTokens = true
        )

        // 1. Device-first hybrid instance: PREFER_ON_DEVICE, maxOutputTokens = 256
        val devConfig = OnDeviceConfig(
            mode = InferenceMode.PREFER_ON_DEVICE,
            maxOutputTokens = 256,
            modelOption = OnDeviceModelOption.PREVIEW
        )
        val devModel = firebaseAi.generativeModel(
            modelName = cloudModel,
            onDeviceConfig = devConfig
        )

        // 2. Cloud-first hybrid instance: PREFER_IN_CLOUD
        val cloudConfig = OnDeviceConfig(
            mode = InferenceMode.PREFER_IN_CLOUD,
            modelOption = OnDeviceModelOption.PREVIEW
        )
        val cloudModelInstance = firebaseAi.generativeModel(
            modelName = cloudModel,
            onDeviceConfig = cloudConfig
        )

        deviceFirstModelCached = devModel
        cloudFirstModelCached = cloudModelInstance
        cachedCloudModelName = cloudModel

        return Pair(devModel, cloudModelInstance)
    }

    fun isOnline(): Boolean {
        val net = connectivityManager?.activeNetwork ?: return false
        val caps = connectivityManager.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    suspend fun translate(
        text: String,
        srcLangCode: String,
        srcLangName: String,
        tgtLangCode: String,
        tgtLangName: String,
        recentContext: List<String> = emptyList(),
        localPolicyOverride: String? = null
    ): TranslationResult = withContext(Dispatchers.IO) {
        val startTime = System.currentTimeMillis()
        val online = isOnline()
        val (deviceFirstModel, cloudFirstModel) = getModels()

        val config = remoteConfigManager.configValues.value

        // Only use local override if it's explicitly set to prefer_device or prefer_cloud
        val effectivePolicy = if (!localPolicyOverride.isNullOrBlank() && localPolicyOverride != "remote" && localPolicyOverride != "smart") {
            localPolicyOverride
        } else {
            config.routingPolicy
        }

        val onDeviceStatus = onDeviceManager.status.value

        // Smart routing selection via pure function
        val decision = decideRouting(
            isOnline = online,
            policy = effectivePolicy,
            srcLang = srcLangCode,
            tgtLang = tgtLangCode,
            validatedLangs = config.onDeviceValidatedLangs,
            onDeviceStatus = onDeviceStatus,
            quotaExceeded = quotaExceededSessionOverride
        )

        val selectedModel = if (decision.modelType == SelectedModelType.DEVICE_FIRST) deviceFirstModel else cloudFirstModel
        val chosenReason = decision.reason

        val prompt = PromptBuilder.buildPrompt(
            template = config.promptTemplate,
            srcLangName = srcLangName,
            tgtLangName = tgtLangName,
            recentContext = recentContext.takeLast(config.maxContextLines),
            textToTranslate = text
        )

        // Execute inference with exponential backoff on busy
        var attempts = 0
        var backoffMs = 300L
        var lastError: Throwable? = null

        while (attempts < 3) {
            try {
                val response = selectedModel.generateContent(prompt)
                val rawOutput = response.text ?: ""
                val cleanOutput = PromptBuilder.cleanTranslationOutput(rawOutput)
                val latency = System.currentTimeMillis() - startTime

                val source = if (response.inferenceSource == InferenceSource.ON_DEVICE) {
                    HybridSource.ON_DEVICE
                } else {
                    HybridSource.IN_CLOUD
                }

                updateTelemetry(source, latency)

                return@withContext TranslationResult(
                    translatedText = cleanOutput,
                    source = source,
                    latencyMs = latency,
                    reason = chosenReason,
                    isOffline = !online
                )
            } catch (t: Throwable) {
                if (t is CancellationException) {
                    throw t
                }
                lastError = t
                val msg = t.message ?: ""
                Log.w(tag, "Inference attempt ${attempts + 1} error: $msg")

                if (msg.contains("PER_APP_BATTERY_USE_QUOTA_EXCEEDED", ignoreCase = true)) {
                    quotaExceededSessionOverride = true
                    Log.i(tag, "AICore quota exceeded: switching rest of session to cloud")
                    break
                }

                if (msg.contains("BUSY", ignoreCase = true)) {
                    attempts++
                    delay(backoffMs)
                    backoffMs *= 2
                    continue
                }

                break
            }
        }

        // Fallback attempt: if deviceFirst failed and we are online, try cloudFirst
        if (selectedModel == deviceFirstModel && online && !quotaExceededSessionOverride) {
            try {
                Log.i(tag, "Falling back from deviceFirst to cloudFirst model...")
                val fallbackResponse = cloudFirstModel.generateContent(prompt)
                val rawOutput = fallbackResponse.text ?: ""
                val cleanOutput = PromptBuilder.cleanTranslationOutput(rawOutput)
                val latency = System.currentTimeMillis() - startTime
                val source = HybridSource.IN_CLOUD
                updateTelemetry(source, latency)

                return@withContext TranslationResult(
                    translatedText = cleanOutput,
                    source = source,
                    latencyMs = latency,
                    reason = "$chosenReason (recovered via Cloud fallback)",
                    isOffline = false
                )
            } catch (fallbackError: Throwable) {
                if (fallbackError is CancellationException) {
                    throw fallbackError
                }
                Log.e(tag, "Fallback cloud inference failed: ${fallbackError.message}")
            }
        }

        val latency = System.currentTimeMillis() - startTime
        val friendlyError = when {
            !online && onDeviceStatus != "AVAILABLE" ->
                "Offline and on-device model is not available. Please connect to the internet."
            lastError?.message?.contains("API has not been enabled", ignoreCase = true) == true ->
                "Enable Firebase AI Logic API in Firebase Console."
            else -> lastError?.message ?: "Translation failed. Please try again."
        }

        TranslationResult(
            translatedText = text,
            source = HybridSource.FAILED,
            latencyMs = latency,
            reason = "$chosenReason (Failed)",
            isOffline = !online,
            error = friendlyError
        )
    }

    private fun updateTelemetry(source: HybridSource, latencyMs: Long) {
        val curr = _telemetry.value
        if (source == HybridSource.ON_DEVICE) {
            val newCount = curr.deviceLines + 1
            val newAvg = ((curr.avgDeviceLatencyMs * curr.deviceLines) + latencyMs) / newCount
            _telemetry.value = curr.copy(
                totalLines = curr.totalLines + 1,
                deviceLines = newCount,
                avgDeviceLatencyMs = newAvg
            )
        } else if (source == HybridSource.IN_CLOUD) {
            val newCount = curr.cloudLines + 1
            val newAvg = ((curr.avgCloudLatencyMs * curr.cloudLines) + latencyMs) / newCount
            _telemetry.value = curr.copy(
                totalLines = curr.totalLines + 1,
                cloudLines = newCount,
                avgCloudLatencyMs = newAvg
            )
        }
    }

    fun resetSessionTelemetry() {
        _telemetry.value = SessionTelemetry()
        quotaExceededSessionOverride = false
    }
}
