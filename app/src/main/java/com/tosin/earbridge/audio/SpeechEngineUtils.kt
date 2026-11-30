package com.tosin.earbridge.audio

import android.speech.SpeechRecognizer

data class SpeechError(
    val message: String,
    val errorCode: Int,
    val canOpenSettings: Boolean = false,
    val isFatal: Boolean = false
)

object SpeechEngineUtils {

    fun toBcp47(code: String): String = when (code.lowercase().trim()) {
        "en" -> "en-US"
        "fr" -> "fr-FR"
        "es" -> "es-ES"
        "pt" -> "pt-PT"
        "de" -> "de-DE"
        "zh" -> "zh-CN"
        "hi" -> "hi-IN"
        "ko" -> "ko-KR"
        "ar" -> "ar-SA"
        "sw" -> "sw-KE"
        "yo" -> "yo-NG"
        "ha" -> "ha-NG"
        "ig" -> "ig-NG"
        "pcm" -> "en-NG"
        else -> code
    }

    enum class ErrorCategory {
        BENIGN,
        TRANSIENT,
        FATAL
    }

    fun classifyError(errorCode: Int): ErrorCategory = when (errorCode) {
        SpeechRecognizer.ERROR_NO_MATCH,
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> ErrorCategory.BENIGN

        SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
        SpeechRecognizer.ERROR_NETWORK,
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
        SpeechRecognizer.ERROR_SERVER,
        SpeechRecognizer.ERROR_CLIENT,
        10, // ERROR_TOO_MANY_REQUESTS (API 31)
        11, // ERROR_SERVER_DISCONNECTED (API 31)
        14, // ERROR_CANNOT_CHECK_SUPPORT (API 33)
        15  // ERROR_CANNOT_LISTEN_TO_DOWNLOAD_EVENTS (API 34)
        -> ErrorCategory.TRANSIENT

        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS,
        SpeechRecognizer.ERROR_AUDIO,
        12, // ERROR_LANGUAGE_NOT_SUPPORTED (API 31)
        13  // ERROR_LANGUAGE_UNAVAILABLE (API 31)
        -> ErrorCategory.FATAL

        else -> ErrorCategory.TRANSIENT
    }

    fun getFriendlyErrorMessage(errorCode: Int, languageTag: String): SpeechError {
        return when (errorCode) {
            12, 13 -> SpeechError(
                message = "Speech recognition for $languageTag isn't installed. Install it in Settings → Google → Speech / Offline speech recognition, or switch to cloud.",
                errorCode = errorCode,
                canOpenSettings = true,
                isFatal = true
            )
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> SpeechError(
                message = "Microphone permission is required to listen.",
                errorCode = errorCode,
                canOpenSettings = true,
                isFatal = true
            )
            SpeechRecognizer.ERROR_AUDIO -> SpeechError(
                message = "Audio recording hardware error. Please check your microphone.",
                errorCode = errorCode,
                canOpenSettings = false,
                isFatal = true
            )
            SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> SpeechError(
                message = "Network error during speech recognition. Reconnecting...",
                errorCode = errorCode,
                canOpenSettings = false,
                isFatal = false
            )
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> SpeechError(
                message = "Speech recognizer is busy. Retrying...",
                errorCode = errorCode,
                canOpenSettings = false,
                isFatal = false
            )
            10 -> SpeechError(
                message = "Too many speech requests sent to server. Cooling down...",
                errorCode = errorCode,
                canOpenSettings = false,
                isFatal = false
            )
            else -> SpeechError(
                message = "Speech recognition error ($errorCode).",
                errorCode = errorCode,
                canOpenSettings = false,
                isFatal = false
            )
        }
    }

    /**
     * Filters out very short noise fragments (< 2 chars), wake phrases ("hey google"),
     * and short 1-2 word utterances with extremely low explicit confidence (< 0.15f).
     * Never drops on unknown confidence (0.0 or -1), and never drops utterances with 3+ words.
     */
    fun shouldDropUtterance(text: String, confidence: Float?): Boolean {
        val trimmed = text.trim()
        if (trimmed.length < 2) return true
        if (!trimmed.any { it.isLetterOrDigit() }) return true

        val lower = trimmed.lowercase()
        if (lower == "hey google" || lower == "ok google" ||
            lower.startsWith("hey google ") || lower.startsWith("ok google ")
        ) {
            return true
        }

        val wordCount = trimmed.split(Regex("\\s+")).count { it.isNotBlank() }
        if (wordCount >= 3) {
            return false
        }

        // Only drop 1-2 word utterances if confidence is known, positive, and < 0.15f
        if (confidence != null && confidence > 0f && confidence < 0.15f && wordCount <= 2) {
            return true
        }

        return false
    }
}
