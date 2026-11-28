package com.tosin.earbridge

import com.tosin.earbridge.ai.SelectedModelType
import com.tosin.earbridge.ai.TranslationRouter
import com.tosin.earbridge.audio.SpeechEngineUtils
import android.speech.SpeechRecognizer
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
            validatedLangs = listOf("en", "ko"),
            onDeviceStatus = "AVAILABLE",
            quotaExceeded = false
        )
        assertEquals(SelectedModelType.DEVICE_FIRST, decision.modelType)
        assertTrue(decision.reason.contains("offline"))
    }

    @Test
    fun testRouting_whenOnlineValidatedPairAvailable_prefersDevice() {
        val decision = TranslationRouter.decideRouting(
            isOnline = true,
            policy = "smart",
            srcLang = "en",
            tgtLang = "ko",
            validatedLangs = listOf("en", "ko"),
            onDeviceStatus = "AVAILABLE",
            quotaExceeded = false
        )
        assertEquals(SelectedModelType.DEVICE_FIRST, decision.modelType)
        assertTrue(decision.reason.contains("validated pair"))
    }

    @Test
    fun testRouting_whenOnlineUnvalidatedPair_prefersCloud() {
        val decision = TranslationRouter.decideRouting(
            isOnline = true,
            policy = "smart",
            srcLang = "yo",
            tgtLang = "en",
            validatedLangs = listOf("en", "ko"),
            onDeviceStatus = "AVAILABLE",
            quotaExceeded = false
        )
        assertEquals(SelectedModelType.CLOUD_FIRST, decision.modelType)
        assertTrue(decision.reason.contains("multilingual cloud"))
    }

    @Test
    fun testRouting_whenValidatedPairButNanoUnavailable_prefersCloud() {
        val decision = TranslationRouter.decideRouting(
            isOnline = true,
            policy = "smart",
            srcLang = "en",
            tgtLang = "ko",
            validatedLangs = listOf("en", "ko"),
            onDeviceStatus = "UNAVAILABLE",
            quotaExceeded = false
        )
        assertEquals(SelectedModelType.CLOUD_FIRST, decision.modelType)
    }

    @Test
    fun testRouting_whenPolicyOverridePreferDevice() {
        val decision = TranslationRouter.decideRouting(
            isOnline = true,
            policy = "prefer_device",
            srcLang = "es",
            tgtLang = "fr",
            validatedLangs = listOf("en", "ko"),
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
            tgtLang = "ko",
            validatedLangs = listOf("en", "ko"),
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
            tgtLang = "ko",
            validatedLangs = listOf("en", "ko"),
            onDeviceStatus = "AVAILABLE",
            quotaExceeded = true
        )
        assertEquals(SelectedModelType.CLOUD_FIRST, decision.modelType)
        assertTrue(decision.reason.contains("quota reached"))
    }

    // Unit tests for toBcp47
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

    // Unit tests for speech-error classification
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
