package com.tosin.earbridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RoutingLogicTest {

    data class Decision(
        val isDevicePreferred: Boolean,
        val reason: String
    )

    private fun evaluateRouting(
        isOnline: Boolean,
        policy: String,
        srcLang: String,
        tgtLang: String,
        validatedLangs: List<String>,
        onDeviceStatus: String,
        quotaExceeded: Boolean
    ): Decision {
        if (!isOnline) {
            return Decision(true, "smart: offline mode (Gemini Nano)")
        }

        if (quotaExceeded) {
            return Decision(false, "smart: AICore battery quota reached → Cloud")
        }

        when (policy) {
            "prefer_device" -> return Decision(true, "policy: user override prefer_device")
            "prefer_cloud" -> return Decision(false, "policy: user override prefer_cloud")
            else -> {
                val srcLower = srcLang.lowercase()
                val tgtLower = tgtLang.lowercase()
                val isPairValidated = validatedLangs.contains(srcLower) && validatedLangs.contains(tgtLower)

                return if (isPairValidated && onDeviceStatus == "AVAILABLE") {
                    Decision(true, "smart: validated pair ($srcLang ↔ $tgtLang · On-Device Nano)")
                } else {
                    Decision(false, "smart: multilingual cloud engine ($tgtLang)")
                }
            }
        }
    }

    @Test
    fun testRouting_whenOffline_prefersDevice() {
        val decision = evaluateRouting(
            isOnline = false,
            policy = "smart",
            srcLang = "fr",
            tgtLang = "en",
            validatedLangs = listOf("en", "ko"),
            onDeviceStatus = "AVAILABLE",
            quotaExceeded = false
        )
        assertTrue(decision.isDevicePreferred)
        assertTrue(decision.reason.contains("offline"))
    }

    @Test
    fun testRouting_whenOnlineValidatedPairAvailable_prefersDevice() {
        val decision = evaluateRouting(
            isOnline = true,
            policy = "smart",
            srcLang = "en",
            tgtLang = "ko",
            validatedLangs = listOf("en", "ko"),
            onDeviceStatus = "AVAILABLE",
            quotaExceeded = false
        )
        assertTrue(decision.isDevicePreferred)
        assertTrue(decision.reason.contains("validated pair"))
    }

    @Test
    fun testRouting_whenOnlineUnvalidatedPair_prefersCloud() {
        val decision = evaluateRouting(
            isOnline = true,
            policy = "smart",
            srcLang = "yo",
            tgtLang = "en",
            validatedLangs = listOf("en", "ko"),
            onDeviceStatus = "AVAILABLE",
            quotaExceeded = false
        )
        assertEquals(false, decision.isDevicePreferred)
        assertTrue(decision.reason.contains("multilingual cloud"))
    }

    @Test
    fun testRouting_whenValidatedPairButNanoUnavailable_prefersCloud() {
        val decision = evaluateRouting(
            isOnline = true,
            policy = "smart",
            srcLang = "en",
            tgtLang = "ko",
            validatedLangs = listOf("en", "ko"),
            onDeviceStatus = "UNAVAILABLE",
            quotaExceeded = false
        )
        assertEquals(false, decision.isDevicePreferred)
    }

    @Test
    fun testRouting_whenPolicyOverridePreferDevice() {
        val decision = evaluateRouting(
            isOnline = true,
            policy = "prefer_device",
            srcLang = "es",
            tgtLang = "fr",
            validatedLangs = listOf("en", "ko"),
            onDeviceStatus = "AVAILABLE",
            quotaExceeded = false
        )
        assertTrue(decision.isDevicePreferred)
        assertTrue(decision.reason.contains("prefer_device"))
    }

    @Test
    fun testRouting_whenPolicyOverridePreferCloud() {
        val decision = evaluateRouting(
            isOnline = true,
            policy = "prefer_cloud",
            srcLang = "en",
            tgtLang = "ko",
            validatedLangs = listOf("en", "ko"),
            onDeviceStatus = "AVAILABLE",
            quotaExceeded = false
        )
        assertEquals(false, decision.isDevicePreferred)
        assertTrue(decision.reason.contains("prefer_cloud"))
    }

    @Test
    fun testRouting_whenQuotaExceeded_switchesToCloud() {
        val decision = evaluateRouting(
            isOnline = true,
            policy = "smart",
            srcLang = "en",
            tgtLang = "ko",
            validatedLangs = listOf("en", "ko"),
            onDeviceStatus = "AVAILABLE",
            quotaExceeded = true
        )
        assertEquals(false, decision.isDevicePreferred)
        assertTrue(decision.reason.contains("quota reached"))
    }
}
