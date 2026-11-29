package com.tosin.earbridge.data.model

import java.util.UUID

enum class MessageDirection {
    LISTEN, // Them -> Me (played in earbuds or speaker)
    REPLY   // Me -> Them (spoken aloud via phone speaker)
}

data class Utterance(
    val text: String,
    val langCode: String,
    val direction: MessageDirection
)

enum class HybridSource(val label: String) {
    ON_DEVICE("On-device · Nano"),
    IN_CLOUD("Cloud · Gemini"),
    OFFLINE("Offline · Local Cache"),
    FAILED("Error")
}

data class TranslationLine(
    val id: String = UUID.randomUUID().toString(),
    val direction: MessageDirection = MessageDirection.LISTEN,
    val original: String = "",
    val translated: String = "",
    val srcLang: String = "fr",
    val tgtLang: String = "en",
    val inferenceSource: HybridSource = HybridSource.IN_CLOUD,
    val latencyMs: Long = 0L,
    val routeReason: String = "",
    val isOffline: Boolean = false,
    val translationError: String? = null,
    val voiceNotice: String? = null,
    val isSpokenAloud: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

data class TranslationSession(
    val id: String = UUID.randomUUID().toString(),
    val createdAt: Long = System.currentTimeMillis(),
    val srcLang: String = "fr",
    val tgtLang: String = "en",
    val title: String = "Live Translation",
    val deviceLines: Int = 0,
    val cloudLines: Int = 0,
    val avgDeviceMs: Long = 0L,
    val avgCloudMs: Long = 0L,
    val lines: List<TranslationLine> = emptyList()
)

data class SupportedLanguage(
    val code: String,
    val name: String,
    val nativeName: String,
    val flag: String,
    val supportsAsSource: Boolean = true,
    val supportsTtsVoice: Boolean = true
)

object LanguageCatalog {
    val languages = listOf(
        SupportedLanguage("en", "English", "English", "🇺🇸"),
        SupportedLanguage("fr", "French", "Français", "🇫🇷"),
        SupportedLanguage("es", "Spanish", "Español", "🇪🇸"),
        SupportedLanguage("pt", "Portuguese", "Português", "🇵🇹"),
        SupportedLanguage("ar", "Arabic", "العربية", "🇸🇦"),
        SupportedLanguage("de", "German", "Deutsch", "🇩🇪"),
        SupportedLanguage("zh", "Chinese", "中文", "🇨🇳"),
        SupportedLanguage("hi", "Hindi", "हिन्दी", "🇮🇳"),
        SupportedLanguage("ko", "Korean", "한국어", "🇰🇷"),
        SupportedLanguage("sw", "Swahili", "Kiswahili", "🇰🇪"),
        SupportedLanguage("yo", "Yoruba", "Èdè Yorùbá", "🇳🇬"),
        SupportedLanguage("ha", "Hausa", "Harshen Hausa", "🇳🇬"),
        SupportedLanguage("ig", "Igbo", "Asụsụ Igbo", "🇳🇬"),
        SupportedLanguage("pcm", "Nigerian Pidgin", "Naijá", "🇳🇬", supportsAsSource = false)
    )

    fun findByCode(code: String): SupportedLanguage {
        return languages.firstOrNull { it.code.equals(code, ignoreCase = true) }
            ?: SupportedLanguage(code, code.uppercase(), code.uppercase(), "🌐")
    }
}

sealed class AudioOutputRoute {
    data class Earbuds(val deviceName: String) : AudioOutputRoute()
    object WiredHeadset : AudioOutputRoute()
    object BuiltinSpeaker : AudioOutputRoute()

    fun displayLabel(): String = when (this) {
        is Earbuds -> if (deviceName.isNotBlank()) deviceName else "Earbuds"
        is WiredHeadset -> "Wired Headphones"
        is BuiltinSpeaker -> "Phone Speaker"
    }
}
