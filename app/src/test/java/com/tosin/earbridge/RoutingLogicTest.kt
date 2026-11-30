package com.tosin.earbridge

import android.speech.SpeechRecognizer
import com.tosin.earbridge.ai.SelectedModelType
import com.tosin.earbridge.ai.TranslationRouter
import com.tosin.earbridge.audio.SpeechEngineUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoutingLogicTest {

    @Test
    fun testRouting_whenOffline_prefersDevice() {
        val decision = TranslationRouter.decideRouting(
            isOnline = false,
            policy = "smart",
            srcLang = "fr",
            tgtLang = "en",
            validatedLangs = listOf("en", "fr", "es", "de", "pt", "ko", "zh", "hi", "ar"),
            onDeviceStatus = "AVAILABLE",
            quotaExceeded = false
        )
        assertEquals(SelectedModelType.DEVICE_FIRST, decision.modelType)
        assertTrue(decision.reason.contains("offline"))
    }

    @Test
    fun testRouting_whenAvailableAndSupportedPair_prefersDevice() {
        val decision = TranslationRouter.decideRouting(
            isOnline = true,
            policy = "smart",
            srcLang = "en",
            tgtLang = "fr",
            validatedLangs = listOf("en", "fr", "es", "de", "pt", "ko", "zh", "hi", "ar"),
            onDeviceStatus = "AVAILABLE",
            quotaExceeded = false
        )
        assertEquals(SelectedModelType.DEVICE_FIRST, decision.modelType)
        assertTrue(decision.reason.contains("On-device · Nano · private"))
    }

    @Test
    fun testRouting_whenCheckingAndSupportedPair_routesToCloudFirstWithNanoNotReadyReason() {
        val decision = TranslationRouter.decideRouting(
            isOnline = true,
            policy = "smart",
            srcLang = "en",
            tgtLang = "fr",
            validatedLangs = listOf("en", "fr", "es", "de", "pt", "ko", "zh", "hi", "ar"),
            onDeviceStatus = "CHECKING",
            quotaExceeded = false
        )
        assertEquals(SelectedModelType.CLOUD_FIRST, decision.modelType)
        assertEquals("cloud: Nano not ready", decision.reason)
    }

    @Test
    fun testRouting_lowResourceLanguages_routeToCloud() {
        val lowResourceLangs = listOf("yo", "ha", "ig", "pcm", "sw")
        for (lang in lowResourceLangs) {
            val decision = TranslationRouter.decideRouting(
                isOnline = true,
                policy = "smart",
                srcLang = lang,
                tgtLang = "en",
                validatedLangs = listOf("en", "fr", "es", "de", "pt", "ko", "zh", "hi", "ar"),
                onDeviceStatus = "AVAILABLE",
                quotaExceeded = false
            )
            assertEquals(SelectedModelType.CLOUD_FIRST, decision.modelType)
            assertTrue("Expected low-resource reason for $lang", decision.reason.contains("cloud: low-resource language needs Gemini cloud"))
        }
    }

    @Test
    fun testRouting_whenNanoDownloadable_routesToCloudWithDownloadingReason() {
        val decision = TranslationRouter.decideRouting(
            isOnline = true,
            policy = "smart",
            srcLang = "en",
            tgtLang = "fr",
            validatedLangs = listOf("en", "fr", "es", "de", "pt", "ko", "zh", "hi", "ar"),
            onDeviceStatus = "DOWNLOADABLE",
            quotaExceeded = false,
            downloadBytes = 42 * 1024 * 1024L
        )
        assertEquals(SelectedModelType.CLOUD_FIRST, decision.modelType)
        assertEquals("cloud: Nano downloading (42 MB)", decision.reason)
    }

    @Test
    fun testRouting_whenNanoUnavailable_routesToCloudWithUnsupportedReason() {
        val decision = TranslationRouter.decideRouting(
            isOnline = true,
            policy = "smart",
            srcLang = "en",
            tgtLang = "fr",
            validatedLangs = listOf("en", "fr", "es", "de", "pt", "ko", "zh", "hi", "ar"),
            onDeviceStatus = "UNAVAILABLE",
            quotaExceeded = false
        )
        assertEquals(SelectedModelType.CLOUD_FIRST, decision.modelType)
        assertEquals("cloud: Gemini Nano not supported on this phone", decision.reason)
    }

    @Test
    fun testRouting_whenLanguageNotSupportedOnDevice_routesToCloud() {
        val decision = TranslationRouter.decideRouting(
            isOnline = true,
            policy = "smart",
            srcLang = "en",
            tgtLang = "ja", // ja not in validated list
            validatedLangs = listOf("en", "fr", "es", "de", "pt", "ko", "zh", "hi", "ar"),
            onDeviceStatus = "AVAILABLE",
            quotaExceeded = false
        )
        assertEquals(SelectedModelType.CLOUD_FIRST, decision.modelType)
        assertEquals("cloud: language not supported on-device", decision.reason)
    }

    @Test
    fun testRouting_privateMode_deviceOnly() {
        val decision = TranslationRouter.decideRouting(
            isOnline = true,
            policy = "private_mode_on_device",
            srcLang = "en",
            tgtLang = "fr",
            validatedLangs = listOf("en", "fr", "es", "de", "pt", "ko", "zh", "hi", "ar"),
            onDeviceStatus = "AVAILABLE",
            quotaExceeded = false
        )
        assertEquals(SelectedModelType.DEVICE_ONLY, decision.modelType)
        assertTrue(decision.reason.contains("private"))
    }

    @Test
    fun testRouting_whenPolicyOverridePreferDevice() {
        val decision = TranslationRouter.decideRouting(
            isOnline = true,
            policy = "prefer_device",
            srcLang = "es",
            tgtLang = "fr",
            validatedLangs = listOf("en", "fr", "es", "de", "pt"),
            onDeviceStatus = "AVAILABLE",
            quotaExceeded = false
        )
        assertEquals(SelectedModelType.DEVICE_FIRST, decision.modelType)
        assertTrue(decision.reason.contains("prefer_device"))
    }

    @Test
    fun testRouting_whenPolicyOverridePreferCloud() {
        val decision = TranslationRouter.decideRouting(
            isOnline = true,
            policy = "prefer_cloud",
            srcLang = "en",
            tgtLang = "fr",
            validatedLangs = listOf("en", "fr", "es", "de", "pt"),
            onDeviceStatus = "AVAILABLE",
            quotaExceeded = false
        )
        assertEquals(SelectedModelType.CLOUD_FIRST, decision.modelType)
        assertTrue(decision.reason.contains("prefer_cloud"))
    }

    @Test
    fun testRouting_whenQuotaExceeded_switchesToCloud() {
        val decision = TranslationRouter.decideRouting(
            isOnline = true,
            policy = "smart",
            srcLang = "en",
            tgtLang = "fr",
            validatedLangs = listOf("en", "fr", "es", "de", "pt"),
            onDeviceStatus = "AVAILABLE",
            quotaExceeded = true
        )
        assertEquals(SelectedModelType.CLOUD_FIRST, decision.modelType)
        assertTrue(decision.reason.contains("quota reached"))
    }

    @Test
    fun testPrivacyGuard_redactAndRestoreSpans() {
        val input = "Please call +2348012345678 and pay 5000 naira"
        val redacted = TranslationRouter.redactSpansLocally(input)
        assertTrue(redacted.redactedText.contains("[PHONE]"))
        assertTrue(redacted.redactedText.contains("[AMOUNT]"))
        assertFalse(redacted.redactedText.contains("+2348012345678"))

        // Simulate cloud translation preserving placeholders
        val translatedWithPlaceholders = "Veuillez appeler [PHONE] et payer [AMOUNT]"
        val restored = TranslationRouter.restoreSpansLocally(translatedWithPlaceholders, redacted.replacements)
        assertTrue(restored.contains("+2348012345678"))
        assertTrue(restored.contains("5000 naira"))
    }

    @Test
    fun testToBcp47_mappings() {
        assertEquals("fr-FR", SpeechEngineUtils.toBcp47("fr"))
        assertEquals("en-US", SpeechEngineUtils.toBcp47("en"))
        assertEquals("es-ES", SpeechEngineUtils.toBcp47("es"))
        assertEquals("pt-PT", SpeechEngineUtils.toBcp47("pt"))
        assertEquals("de-DE", SpeechEngineUtils.toBcp47("de"))
        assertEquals("zh-CN", SpeechEngineUtils.toBcp47("zh"))
        assertEquals("hi-IN", SpeechEngineUtils.toBcp47("hi"))
        assertEquals("ko-KR", SpeechEngineUtils.toBcp47("ko"))
        assertEquals("ar-SA", SpeechEngineUtils.toBcp47("ar"))
        assertEquals("sw-KE", SpeechEngineUtils.toBcp47("sw"))
        assertEquals("yo-NG", SpeechEngineUtils.toBcp47("yo"))
        assertEquals("ha-NG", SpeechEngineUtils.toBcp47("ha"))
        assertEquals("ig-NG", SpeechEngineUtils.toBcp47("ig"))
        assertEquals("en-NG", SpeechEngineUtils.toBcp47("pcm"))
        assertEquals("ja-JP", SpeechEngineUtils.toBcp47("ja-JP"))
    }

    @Test
    fun testConfidenceAndNoiseFilter() {
        // Drop < 2 chars
        assertTrue(SpeechEngineUtils.shouldDropUtterance("a", 0.9f))
        assertTrue(SpeechEngineUtils.shouldDropUtterance("", 0.9f))
        assertTrue(SpeechEngineUtils.shouldDropUtterance(" ", null))

        // Confidence < 0.15 on 1-2 words dropped
        assertTrue(SpeechEngineUtils.shouldDropUtterance("Hello world", 0.10f))
        assertFalse(SpeechEngineUtils.shouldDropUtterance("Hello world", 0.20f))
        assertFalse(SpeechEngineUtils.shouldDropUtterance("Hello world", null))
        assertFalse(SpeechEngineUtils.shouldDropUtterance("Hello world", 0.0f))
        assertFalse(SpeechEngineUtils.shouldDropUtterance("Hello world", -1.0f))

        // Utterance of 3+ words NEVER dropped regardless of low confidence
        assertFalse(SpeechEngineUtils.shouldDropUtterance("Hello beautiful world", 0.05f))
        assertFalse(SpeechEngineUtils.shouldDropUtterance("Hello beautiful world", 0.10f))

        // Drop wake-word noise
        assertTrue(SpeechEngineUtils.shouldDropUtterance("hey google", 0.95f))
        assertTrue(SpeechEngineUtils.shouldDropUtterance("Hey Google", 0.95f))
        assertTrue(SpeechEngineUtils.shouldDropUtterance("ok google", 0.95f))
        assertTrue(SpeechEngineUtils.shouldDropUtterance("hey google what is the time", 0.95f))
        assertTrue(SpeechEngineUtils.shouldDropUtterance("ok google play music", 0.95f))

        // Accept normal valid speech
        assertFalse(SpeechEngineUtils.shouldDropUtterance("Good morning, how are you?", 0.85f))
        assertFalse(SpeechEngineUtils.shouldDropUtterance("Where is the train station?", 0.92f))
    }

    @Test
    fun testSpeechError_classification() {
        assertEquals(
            SpeechEngineUtils.ErrorCategory.BENIGN,
            SpeechEngineUtils.classifyError(SpeechRecognizer.ERROR_NO_MATCH)
        )
        assertEquals(
            SpeechEngineUtils.ErrorCategory.BENIGN,
            SpeechEngineUtils.classifyError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        )

        assertEquals(
            SpeechEngineUtils.ErrorCategory.TRANSIENT,
            SpeechEngineUtils.classifyError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
        )
        assertEquals(
            SpeechEngineUtils.ErrorCategory.TRANSIENT,
            SpeechEngineUtils.classifyError(SpeechRecognizer.ERROR_NETWORK)
        )
        assertEquals(
            SpeechEngineUtils.ErrorCategory.TRANSIENT,
            SpeechEngineUtils.classifyError(10) // TOO_MANY_REQUESTS
        )

        assertEquals(
            SpeechEngineUtils.ErrorCategory.FATAL,
            SpeechEngineUtils.classifyError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)
        )
        assertEquals(
            SpeechEngineUtils.ErrorCategory.FATAL,
            SpeechEngineUtils.classifyError(12) // LANGUAGE_NOT_SUPPORTED
        )
        assertEquals(
            SpeechEngineUtils.ErrorCategory.FATAL,
            SpeechEngineUtils.classifyError(13) // LANGUAGE_UNAVAILABLE
        )
    }
}
