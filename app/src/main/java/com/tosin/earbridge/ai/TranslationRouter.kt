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
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import com.tosin.earbridge.audio.ConversationAudioUtils
import com.tosin.earbridge.audio.ConversationResult
import com.tosin.earbridge.data.model.HybridSource
import com.tosin.earbridge.data.model.TranslationSession
import com.tosin.earbridge.data.remote.RemoteConfigManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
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

data class PrivacyGuardStats(
    val keptOnDevice: Int = 0,
    val redacted: Int = 0,
    val cloudClean: Int = 0
)

enum class SelectedModelType {
    DEVICE_FIRST,
    CLOUD_FIRST,
    DEVICE_ONLY
}

data class RoutingDecision(
    val modelType: SelectedModelType,
    val reason: String
)

data class ModelsHolder(
    val deviceFirst: GenerativeModel,
    val cloudFirst: GenerativeModel,
    val deviceOnly: GenerativeModel
)

data class HybridBenchmarkItem(
    val title: String,
    val inferenceSource: String,
    val latencyMs: Long,
    val outputText: String,
    val error: String? = null
)

data class HybridBenchmarkResult(
    val testSentence: String,
    val onDeviceResult: HybridBenchmarkItem,
    val cloudResult: HybridBenchmarkItem
)

data class RedactedPayload(
    val redactedText: String,
    val replacements: List<Pair<String, String>>
)

class TranslationRouter(
    private val context: Context,
    private val remoteConfigManager: RemoteConfigManager,
    private val onDeviceManager: OnDeviceManager
) {
    private val tag = "TranslationRouter"
    private val routerScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val _telemetry = MutableStateFlow(SessionTelemetry())
    val telemetry: StateFlow<SessionTelemetry> = _telemetry.asStateFlow()

    private val _privacyGuardStats = MutableStateFlow(PrivacyGuardStats())
    val privacyGuardStats: StateFlow<PrivacyGuardStats> = _privacyGuardStats.asStateFlow()

    private var quotaExceededSessionOverride = false

    private var cachedModels: ModelsHolder? = null
    private var cachedCloudModelName: String = ""
    private val modelsWithoutThinking = mutableSetOf<String>()

    companion object {
        val LOW_RESOURCE_LANGS = setOf("yo", "ha", "ig", "pcm", "sw")

        internal fun decideRouting(
            isOnline: Boolean,
            policy: String?,
            srcLang: String,
            tgtLang: String,
            validatedLangs: List<String>,
            onDeviceStatus: String,
            quotaExceeded: Boolean,
            wordCount: Int = 1,
            downloadBytes: Long = 0L
        ): RoutingDecision {
            if (policy == "private_mode_on_device") {
                return RoutingDecision(SelectedModelType.DEVICE_ONLY, "private: user forced on-device only (Gemini Nano)")
            }

            if (!isOnline) {
                return RoutingDecision(SelectedModelType.DEVICE_FIRST, "smart: offline mode (Gemini Nano)")
            }

            if (quotaExceeded) {
                return RoutingDecision(SelectedModelType.CLOUD_FIRST, "smart: AICore battery quota reached → Cloud")
            }

            val p = policy?.lowercase()?.trim()
            if (p == "prefer_device") {
                return RoutingDecision(SelectedModelType.DEVICE_FIRST, "policy: user override prefer_device")
            }
            if (p == "prefer_cloud") {
                return RoutingDecision(SelectedModelType.CLOUD_FIRST, "policy: user override prefer_cloud")
            }

            val srcClean = srcLang.lowercase().trim().substringBefore("-").substringBefore("_")
            val tgtClean = tgtLang.lowercase().trim().substringBefore("-").substringBefore("_")

            // Check low-resource languages first
            if (srcClean in LOW_RESOURCE_LANGS || tgtClean in LOW_RESOURCE_LANGS) {
                return RoutingDecision(SelectedModelType.CLOUD_FIRST, "cloud: low-resource language needs Gemini cloud")
            }

            // Check on-device status
            if (onDeviceStatus == "DOWNLOADABLE" || onDeviceStatus == "DOWNLOADING") {
                val mb = downloadBytes / (1024 * 1024)
                return RoutingDecision(SelectedModelType.CLOUD_FIRST, "cloud: Nano downloading ($mb MB)")
            }

            if (onDeviceStatus == "UNAVAILABLE") {
                return RoutingDecision(SelectedModelType.CLOUD_FIRST, "cloud: Gemini Nano not supported on this phone")
            }

            if (onDeviceStatus != "AVAILABLE") {
                return RoutingDecision(SelectedModelType.CLOUD_FIRST, "cloud: Nano not ready")
            }

            val isPairSupported = validatedLangs.any { it.equals(srcClean, ignoreCase = true) } &&
                    validatedLangs.any { it.equals(tgtClean, ignoreCase = true) }

            return if (isPairSupported) {
                RoutingDecision(SelectedModelType.DEVICE_FIRST, "On-device · Nano · private")
            } else {
                RoutingDecision(SelectedModelType.CLOUD_FIRST, "cloud: language not supported on-device")
            }
        }

        fun redactSpansLocally(text: String): RedactedPayload {
            var processed = text
            val replacements = mutableListOf<Pair<String, String>>()

            // Phone numbers
            val phoneRegex = Regex("""(?:\+?\d{1,4}[-.\s]?)?\(?\d{2,4}\)?[-.\s]?\d{3,4}[-.\s]?\d{3,4}""")
            val phoneMatch = phoneRegex.find(processed)
            if (phoneMatch != null && phoneMatch.value.length >= 7) {
                replacements.add(Pair("[PHONE]", phoneMatch.value))
                processed = processed.replace(phoneMatch.value, "[PHONE]")
            }

            // Amounts / currency
            val amountRegex = Regex("""(?i)(?:[\$€£₦]|USD|NGN|EUR)?\s*\d+(?:[.,]\d+)?\s*(?:[\$€£₦]|USD|NGN|EUR|dollars?|naira|euros?|pounds?)?""")
            val amountMatch = amountRegex.findAll(processed).firstOrNull { m ->
                m.value.any { it.isDigit() } && m.value.trim() != "[PHONE]"
            }
            if (amountMatch != null && amountMatch.value.trim().isNotEmpty()) {
                val amtStr = amountMatch.value.trim()
                replacements.add(Pair("[AMOUNT]", amtStr))
                processed = processed.replace(amtStr, "[AMOUNT]")
            }

            // Names (common honorifics or introductory phrases)
            val nameRegex = Regex("""\b(?:Mr\.|Mrs\.|Ms\.|Dr\.)\s+([A-Z][a-z]+)|\b(?:my name is|I am|named|this is)\s+([A-Z][a-z]+)""", RegexOption.IGNORE_CASE)
            val nameMatch = nameRegex.find(processed)
            if (nameMatch != null) {
                val nameVal = nameMatch.groups[1]?.value ?: nameMatch.groups[2]?.value ?: nameMatch.value
                replacements.add(Pair("[NAME]", nameVal))
                processed = processed.replace(nameVal, "[NAME]")
            }

            return RedactedPayload(processed, replacements)
        }

        fun restoreSpansLocally(translatedText: String, replacements: List<Pair<String, String>>): String {
            var restored = translatedText
            for ((placeholder, original) in replacements) {
                restored = restored.replace(placeholder, original)
                val bare = placeholder.removeSurrounding("[", "]")
                restored = restored.replace(bare, original)
                restored = restored.replace(placeholder.lowercase(), original)
            }
            return restored
        }
    }

    private fun getModels(): ModelsHolder {
        val cloudModel = remoteConfigManager.configValues.value.cloudModelName
        if (cachedModels != null && cachedCloudModelName == cloudModel) {
            return cachedModels!!
        }

        val firebaseAi = Firebase.ai(
            backend = GenerativeBackend.googleAI(),
            useLimitedUseAppCheckTokens = true
        )

        val supportsThinking = cloudModel !in modelsWithoutThinking
        val genConfig = generationConfig {
            maxOutputTokens = 256
            if (supportsThinking) {
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.MINIMAL
                }
            }
        }

        // 1. Device-first hybrid instance: PREFER_ON_DEVICE
        val devConfig = OnDeviceConfig(
            mode = InferenceMode.PREFER_ON_DEVICE,
            maxOutputTokens = 256,
            modelOption = OnDeviceModelOption.PREVIEW
        )
        val devModel = firebaseAi.generativeModel(
            modelName = cloudModel,
            generationConfig = genConfig,
            onDeviceConfig = devConfig
        )

        // 2. Cloud-first hybrid instance: PREFER_IN_CLOUD
        val cloudConfig = OnDeviceConfig(
            mode = InferenceMode.PREFER_IN_CLOUD,
            modelOption = OnDeviceModelOption.PREVIEW
        )
        val cloudModelInstance = firebaseAi.generativeModel(
            modelName = cloudModel,
            generationConfig = genConfig,
            onDeviceConfig = cloudConfig
        )

        // 3. Device-only private mode instance: ONLY_ON_DEVICE
        val devOnlyConfig = OnDeviceConfig(
            mode = InferenceMode.ONLY_ON_DEVICE,
            maxOutputTokens = 256,
            modelOption = OnDeviceModelOption.PREVIEW
        )
        val devOnlyModel = firebaseAi.generativeModel(
            modelName = cloudModel,
            generationConfig = genConfig,
            onDeviceConfig = devOnlyConfig
        )

        val holder = ModelsHolder(devModel, cloudModelInstance, devOnlyModel)
        cachedModels = holder
        cachedCloudModelName = cloudModel

        return holder
    }

    fun isOnline(): Boolean {
        val net = connectivityManager?.activeNetwork ?: return false
        val caps = connectivityManager.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    suspend fun classifySensitivity(text: String, deviceModel: GenerativeModel?): Boolean {
        val phoneRegex = Regex("""(?:\+?\d{1,4}[-.\s]?)?\(?\d{2,4}\)?[-.\s]?\d{3,4}[-.\s]?\d{3,4}""")
        val amountRegex = Regex("""(?i)(\$|€|£|₦|\bUSD\b|\bNGN\b|\bEUR\b|\bdollars?\b|\bnaira\b)""")
        val emailRegex = Regex("""[a-zA-Z0-9_.+-]+@[a-zA-Z0-9-]+\.[a-zA-Z0-9-.]+""")
        val sensitiveWords = Regex("""(?i)\b(pin|password|passport|bvn|nin|account number|credit card|cvv|secret)\b""")

        if (phoneRegex.containsMatchIn(text) || amountRegex.containsMatchIn(text) ||
            emailRegex.containsMatchIn(text) || sensitiveWords.containsMatchIn(text)) {
            return true
        }

        if (deviceModel != null) {
            try {
                val prompt = "Does this utterance contain sensitive personal info (names, identities, phone numbers, passwords, accounts, or amounts)? Answer with EXACTLY one word: SENSITIVE or OK.\nUtterance: \"$text\""
                val response = deviceModel.generateContent(prompt)
                val answer = response.text?.trim()?.uppercase() ?: ""
                if (answer.contains("SENSITIVE")) {
                    return true
                }
            } catch (e: Exception) {
                Log.w(tag, "On-device sensitivity check fallback: ${e.message}")
            }
        }
        return false
    }

    suspend fun redactSpans(text: String, nanoModel: GenerativeModel?): RedactedPayload {
        val local = redactSpansLocally(text)
        if (local.replacements.isNotEmpty()) {
            return local
        }
        if (nanoModel != null) {
            try {
                val prompt = "Redact personal names to [NAME], amounts to [AMOUNT], and phone numbers to [PHONE] in this text. Output ONLY the redacted text.\nText: $text"
                val res = nanoModel.generateContent(prompt).text?.trim() ?: ""
                if (res.contains("[NAME]") || res.contains("[AMOUNT]") || res.contains("[PHONE]")) {
                    return RedactedPayload(res, emptyList())
                }
            } catch (e: Exception) {
                Log.w(tag, "Nano redaction error: ${e.message}")
            }
        }
        return local
    }

    suspend fun translate(
        text: String,
        srcLangCode: String,
        srcLangName: String,
        tgtLangCode: String,
        tgtLangName: String,
        recentContext: List<String> = emptyList(),
        localPolicyOverride: String? = null,
        privacyGuardEnabled: Boolean = true
    ): TranslationResult = withContext(Dispatchers.IO) {
        val startTime = System.currentTimeMillis()
        val online = isOnline()
        val models = getModels()

        val config = remoteConfigManager.configValues.value

        val effectivePolicy = if (!localPolicyOverride.isNullOrBlank() && localPolicyOverride != "remote" && localPolicyOverride != "smart") {
            localPolicyOverride
        } else {
            config.routingPolicy
        }

        val onDeviceStatus = onDeviceManager.status.value
        val downloadBytes = onDeviceManager.bytesDownloaded
        val wordCount = text.trim().split("\\s+".toRegex()).count { it.isNotBlank() }

        if (onDeviceStatus == "DOWNLOADABLE") {
            onDeviceManager.triggerDownloadIfNeeded(routerScope)
        }

        var decision = decideRouting(
            isOnline = online,
            policy = effectivePolicy,
            srcLang = srcLangCode,
            tgtLang = tgtLangCode,
            validatedLangs = config.onDeviceValidatedLangs,
            onDeviceStatus = onDeviceStatus,
            quotaExceeded = quotaExceededSessionOverride,
            wordCount = wordCount,
            downloadBytes = downloadBytes
        )

        // Privacy Guard evaluation
        val srcClean = srcLangCode.lowercase().trim().substringBefore("-").substringBefore("_")
        val tgtClean = tgtLangCode.lowercase().trim().substringBefore("-").substringBefore("_")
        val isPairSupportedOnDevice = config.onDeviceValidatedLangs.any { it.equals(srcClean, ignoreCase = true) } &&
                config.onDeviceValidatedLangs.any { it.equals(tgtClean, ignoreCase = true) } &&
                srcClean !in LOW_RESOURCE_LANGS && tgtClean !in LOW_RESOURCE_LANGS

        var isRedacted = false
        var redactedPayload: RedactedPayload? = null
        var textToTranslate = text

        if (privacyGuardEnabled && onDeviceStatus == "AVAILABLE") {
            val isSensitive = classifySensitivity(text, models.deviceFirst)
            if (isSensitive) {
                if (isPairSupportedOnDevice) {
                    decision = RoutingDecision(SelectedModelType.DEVICE_ONLY, "On-device · kept private")
                    _privacyGuardStats.update { it.copy(keptOnDevice = it.keptOnDevice + 1) }
                } else {
                    redactedPayload = redactSpans(text, models.deviceFirst)
                    textToTranslate = redactedPayload.redactedText
                    isRedacted = true
                    decision = RoutingDecision(SelectedModelType.CLOUD_FIRST, "Cloud · redacted on-device")
                    _privacyGuardStats.update { it.copy(redacted = it.redacted + 1) }
                }
            } else {
                if (decision.modelType == SelectedModelType.CLOUD_FIRST) {
                    _privacyGuardStats.update { it.copy(cloudClean = it.cloudClean + 1) }
                }
            }
        } else {
            if (decision.modelType == SelectedModelType.CLOUD_FIRST) {
                _privacyGuardStats.update { it.copy(cloudClean = it.cloudClean + 1) }
            }
        }

        val selectedModel = when (decision.modelType) {
            SelectedModelType.DEVICE_ONLY -> models.deviceOnly
            SelectedModelType.DEVICE_FIRST -> models.deviceFirst
            SelectedModelType.CLOUD_FIRST -> models.cloudFirst
        }
        val chosenReason = decision.reason

        val prompt = PromptBuilder.buildPrompt(
            template = config.promptTemplate,
            srcLangName = srcLangName,
            tgtLangName = tgtLangName,
            recentContext = recentContext.takeLast(config.maxContextLines),
            textToTranslate = textToTranslate
        )

        var attempts = 0
        var backoffMs = 300L
        var lastError: Throwable? = null
        var currentSelectedModel = selectedModel

        while (attempts < 3) {
            try {
                val fullResponseBuilder = StringBuilder()
                var lastInferenceSource: InferenceSource? = null
                val stream = currentSelectedModel.generateContentStream(prompt)
                stream.collect { chunk ->
                    val chunkText = chunk.text ?: ""
                    fullResponseBuilder.append(chunkText)
                    chunk.inferenceSource?.let {
                        lastInferenceSource = it
                    }
                }

                val rawOutput = fullResponseBuilder.toString()
                var cleanOutput = PromptBuilder.cleanTranslationOutput(rawOutput)

                // Restore sensitive spans locally if redacted
                if (isRedacted && redactedPayload != null && redactedPayload.replacements.isNotEmpty()) {
                    cleanOutput = restoreSpansLocally(cleanOutput, redactedPayload.replacements)
                }

                val latency = System.currentTimeMillis() - startTime

                val source = when (lastInferenceSource) {
                    InferenceSource.ON_DEVICE -> HybridSource.ON_DEVICE
                    InferenceSource.IN_CLOUD -> HybridSource.IN_CLOUD
                    else -> when (decision.modelType) {
                        SelectedModelType.DEVICE_ONLY -> HybridSource.ON_DEVICE
                        SelectedModelType.DEVICE_FIRST -> HybridSource.ON_DEVICE
                        SelectedModelType.CLOUD_FIRST -> HybridSource.IN_CLOUD
                    }
                }

                var finalReason = chosenReason
                if (decision.modelType == SelectedModelType.DEVICE_FIRST && source == HybridSource.IN_CLOUD) {
                    finalReason = "Cloud · fallback (Nano unavailable/busy)"
                }

                updateTelemetry(source, latency)

                return@withContext TranslationResult(
                    translatedText = cleanOutput,
                    source = source,
                    latencyMs = latency,
                    reason = finalReason,
                    isOffline = !online
                )
            } catch (t: Throwable) {
                if (t is CancellationException) {
                    throw t
                }
                lastError = t
                val msg = t.message ?: ""
                Log.w(tag, "Inference attempt ${attempts + 1} error: $msg")

                val currentCloudModel = remoteConfigManager.configValues.value.cloudModelName
                if (msg.contains("thinking", ignoreCase = true) && currentCloudModel !in modelsWithoutThinking) {
                    Log.w(tag, "ThinkingConfig rejected by $currentCloudModel, retrying without thinking: $msg")
                    modelsWithoutThinking.add(currentCloudModel)
                    cachedModels = null
                    val refreshed = getModels()
                    currentSelectedModel = when (decision.modelType) {
                        SelectedModelType.DEVICE_ONLY -> refreshed.deviceOnly
                        SelectedModelType.DEVICE_FIRST -> refreshed.deviceFirst
                        SelectedModelType.CLOUD_FIRST -> refreshed.cloudFirst
                    }
                    continue
                }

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

        // If private mode (device-only), NEVER fall back to cloud
        if (decision.modelType == SelectedModelType.DEVICE_ONLY) {
            val latency = System.currentTimeMillis() - startTime
            return@withContext TranslationResult(
                translatedText = text,
                source = HybridSource.FAILED,
                latencyMs = latency,
                reason = chosenReason,
                isOffline = true,
                error = "Private mode needs Gemini Nano — see Engine screen (${lastError?.message ?: "Unavailable"})"
            )
        }

        // Fallback attempt: if deviceFirst failed and we are online, try cloudFirst
        if (selectedModel == models.deviceFirst && online && !quotaExceededSessionOverride) {
            try {
                Log.i(tag, "Falling back from deviceFirst to cloudFirst model...")
                val fallbackResponseBuilder = StringBuilder()
                var fallbackInferenceSource: InferenceSource? = null
                val stream = getModels().cloudFirst.generateContentStream(prompt)
                stream.collect { chunk ->
                    fallbackResponseBuilder.append(chunk.text ?: "")
                    chunk.inferenceSource?.let { fallbackInferenceSource = it }
                }
                val rawOutput = fallbackResponseBuilder.toString()
                var cleanOutput = PromptBuilder.cleanTranslationOutput(rawOutput)

                if (isRedacted && redactedPayload != null && redactedPayload.replacements.isNotEmpty()) {
                    cleanOutput = restoreSpansLocally(cleanOutput, redactedPayload.replacements)
                }

                val latency = System.currentTimeMillis() - startTime
                val source = when (fallbackInferenceSource) {
                    InferenceSource.ON_DEVICE -> HybridSource.ON_DEVICE
                    else -> HybridSource.IN_CLOUD
                }
                updateTelemetry(source, latency)

                return@withContext TranslationResult(
                    translatedText = cleanOutput,
                    source = source,
                    latencyMs = latency,
                    reason = "Cloud · fallback (Nano unavailable/busy)",
                    isOffline = false
                )
            } catch (fallbackError: Throwable) {
                if (fallbackError is CancellationException) {
                    throw fallbackError
                }
                val fbMsg = fallbackError.message ?: ""
                val currentCloudModel = remoteConfigManager.configValues.value.cloudModelName
                if (fbMsg.contains("thinking", ignoreCase = true) && currentCloudModel !in modelsWithoutThinking) {
                    try {
                        Log.w(tag, "Fallback cloud inference rejected thinkingConfig, retrying without thinking")
                        modelsWithoutThinking.add(currentCloudModel)
                        cachedModels = null
                        val retryResponseBuilder = StringBuilder()
                        val retryStream = getModels().cloudFirst.generateContentStream(prompt)
                        retryStream.collect { chunk ->
                            retryResponseBuilder.append(chunk.text ?: "")
                        }
                        val rawOutput = retryResponseBuilder.toString()
                        var cleanOutput = PromptBuilder.cleanTranslationOutput(rawOutput)
                        if (isRedacted && redactedPayload != null && redactedPayload.replacements.isNotEmpty()) {
                            cleanOutput = restoreSpansLocally(cleanOutput, redactedPayload.replacements)
                        }
                        val latency = System.currentTimeMillis() - startTime
                        updateTelemetry(HybridSource.IN_CLOUD, latency)
                        return@withContext TranslationResult(
                            translatedText = cleanOutput,
                            source = HybridSource.IN_CLOUD,
                            latencyMs = latency,
                            reason = "Cloud · fallback (Nano unavailable/busy)",
                            isOffline = false
                        )
                    } catch (e2: Exception) {
                        Log.e(tag, "Retry without thinking in fallback failed: ${e2.message}")
                    }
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

    suspend fun runHybridBenchmark(
        testSentence: String = "Hello, I need directions to the nearest hospital."
    ): HybridBenchmarkResult = withContext(Dispatchers.IO) {
        val models = getModels()
        val prompt = "Translate the following English speech to French. Output ONLY the translation without quotes.\nSPEECH: $testSentence"

        // 1. Run PREFER_ON_DEVICE
        val startDevice = System.currentTimeMillis()
        var deviceItem: HybridBenchmarkItem
        try {
            val devResp = models.deviceFirst.generateContent(prompt)
            val devLatency = System.currentTimeMillis() - startDevice
            val sourceStr = if (devResp.inferenceSource == InferenceSource.ON_DEVICE) {
                "On-Device (Gemini Nano)"
            } else {
                "Cloud (Fallback via PREFER_ON_DEVICE)"
            }
            deviceItem = HybridBenchmarkItem(
                title = "PREFER_ON_DEVICE",
                inferenceSource = sourceStr,
                latencyMs = devLatency,
                outputText = devResp.text?.trim() ?: ""
            )
        } catch (e: Exception) {
            val devLatency = System.currentTimeMillis() - startDevice
            deviceItem = HybridBenchmarkItem(
                title = "PREFER_ON_DEVICE",
                inferenceSource = "Unavailable",
                latencyMs = devLatency,
                outputText = "",
                error = e.message ?: "Failed"
            )
        }

        // 2. Run PREFER_IN_CLOUD
        val startCloud = System.currentTimeMillis()
        var cloudItem: HybridBenchmarkItem
        try {
            val cloudResp = models.cloudFirst.generateContent(prompt)
            val cloudLatency = System.currentTimeMillis() - startCloud
            val sourceStr = if (cloudResp.inferenceSource == InferenceSource.IN_CLOUD) {
                "Cloud (Gemini 3.1 Flash-Lite)"
            } else {
                "On-Device (via PREFER_IN_CLOUD)"
            }
            cloudItem = HybridBenchmarkItem(
                title = "PREFER_IN_CLOUD",
                inferenceSource = sourceStr,
                latencyMs = cloudLatency,
                outputText = cloudResp.text?.trim() ?: ""
            )
        } catch (e: Exception) {
            val cloudLatency = System.currentTimeMillis() - startCloud
            cloudItem = HybridBenchmarkItem(
                title = "PREFER_IN_CLOUD",
                inferenceSource = "Unavailable",
                latencyMs = cloudLatency,
                outputText = "",
                error = e.message ?: "Failed"
            )
        }

        HybridBenchmarkResult(testSentence, deviceItem, cloudItem)
    }

    suspend fun summarizeSessionOnDevice(session: TranslationSession): String = withContext(Dispatchers.IO) {
        val transcript = session.lines.joinToString("\n") { "[${it.srcLang}→${it.tgtLang}]: ${it.translated}" }
        if (transcript.isBlank()) return@withContext "No conversation lines in this session."

        val models = getModels()
        val prompt = "Summarize the following live translation conversation transcript into exactly 3 concise bullet points. Each bullet must start with '• ':\n\n$transcript"
        return@withContext try {
            val response = models.deviceFirst.generateContent(prompt)
            response.text?.trim() ?: "Could not generate summary."
        } catch (e: Exception) {
            "On-device summary unavailable: ${e.message}"
        }
    }

    suspend fun processConversationAudio(
        wavBytes: ByteArray,
        src: com.tosin.earbridge.data.model.SupportedLanguage,
        tgt: com.tosin.earbridge.data.model.SupportedLanguage
    ): Pair<ConversationResult, Long> = withContext(Dispatchers.IO) {
        val startTime = System.currentTimeMillis()
        val cloudModel = remoteConfigManager.configValues.value.cloudModelName
        val supportsThinking = cloudModel !in modelsWithoutThinking

        val firebaseAi = Firebase.ai(
            backend = GenerativeBackend.googleAI(),
            useLimitedUseAppCheckTokens = true
        )

        val srcCode = src.code
        val tgtCode = tgt.code

        fun createConversationModel(withThinking: Boolean): GenerativeModel {
            val genConfig = generationConfig {
                temperature = 0.2f
                responseMimeType = "application/json"
                responseSchema = Schema.obj(
                    mapOf(
                        "detected" to Schema.enumeration(listOf("src", "tgt", "other", "noise", srcCode, tgtCode)),
                        "transcript" to Schema.string(),
                        "translation" to Schema.string()
                    )
                )
                maxOutputTokens = 300
                if (withThinking) {
                    thinkingConfig = thinkingConfig {
                        thinkingLevel = ThinkingLevel.MINIMAL
                    }
                }
            }
            return firebaseAi.generativeModel(
                modelName = cloudModel,
                generationConfig = genConfig
            )
        }

        val promptText = "Two people are talking: one speaks ${src.name} (src: ${src.code}), the other speaks ${tgt.name} (tgt: ${tgt.code}). Identify which language this audio is in: set detected to 'src' if ${src.name}, 'tgt' if ${tgt.name}, or 'noise'/'other'. Transcribe it exactly, then translate it into the OTHER language. Natural spoken style; keep names and numbers. If it is silence, noise, or background audio, return detected='noise'."

        var model = createConversationModel(supportsThinking)
        val inputContent = content {
            inlineData(wavBytes, "audio/wav")
            text(promptText)
        }

        val responseText = try {
            val resp = model.generateContent(inputContent)
            resp.text ?: ""
        } catch (e: Exception) {
            val msg = e.message ?: ""
            if (msg.contains("thinking", ignoreCase = true) && supportsThinking) {
                Log.w(tag, "Conversation model rejected thinkingConfig, retrying without thinking")
                modelsWithoutThinking.add(cloudModel)
                model = createConversationModel(false)
                model.generateContent(inputContent).text ?: ""
            } else {
                throw e
            }
        }

        val parsed = ConversationAudioUtils.parseConversationResponse(responseText, srcCode, tgtCode)
            ?: throw IllegalStateException("Malformed conversation response JSON: $responseText")

        val latency = System.currentTimeMillis() - startTime
        return@withContext Pair(parsed, latency)
    }

    suspend fun sanitizeTranscriptForPersistence(transcript: String, privacyGuardEnabled: Boolean): String {
        if (!privacyGuardEnabled) return transcript
        val onDeviceStatus = onDeviceManager.status.value
        if (onDeviceStatus != "AVAILABLE") return transcript
        return try {
            val models = getModels()
            val isSensitive = classifySensitivity(transcript, models.deviceFirst)
            if (isSensitive) {
                val payload = redactSpans(transcript, models.deviceFirst)
                payload.redactedText
            } else {
                transcript
            }
        } catch (e: Exception) {
            Log.w(tag, "Privacy guard check in conversation mode failed: ${e.message}")
            transcript
        }
    }

    fun updateTelemetry(source: HybridSource, latencyMs: Long) {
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
        _privacyGuardStats.value = PrivacyGuardStats()
        quotaExceededSessionOverride = false
    }
}
