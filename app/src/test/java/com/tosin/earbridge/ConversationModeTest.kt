package com.tosin.earbridge

import com.tosin.earbridge.audio.ConversationAudioUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ConversationModeTest {

    @Test
    fun testWavHeaderBuilder_validHeaderAndPcmPreservation() {
        // Create 1000 samples of 16-bit PCM (2000 bytes)
        val pcmData = ByteArray(2000) { (it % 128).toByte() }
        val wavBytes = ConversationAudioUtils.buildWavBytes(
            pcmData = pcmData,
            sampleRate = 16000,
            numChannels = 1,
            bitsPerSample = 16
        )

        // 1. Length must be 44 + pcmLen
        assertEquals(44 + 2000, wavBytes.size)

        val bb = ByteBuffer.wrap(wavBytes).order(ByteOrder.LITTLE_ENDIAN)

        // 2. RIFF Chunk Descriptor
        val riff = ByteArray(4)
        bb.get(riff)
        assertEquals("RIFF", String(riff))

        val totalDataLen = bb.int
        assertEquals(36 + 2000, totalDataLen)

        val wave = ByteArray(4)
        bb.get(wave)
        assertEquals("WAVE", String(wave))

        // 3. "fmt " Subchunk
        val fmt = ByteArray(4)
        bb.get(fmt)
        assertEquals("fmt ", String(fmt))

        val subchunk1Size = bb.int
        assertEquals(16, subchunk1Size)

        val audioFormat = bb.short
        assertEquals(1.toShort(), audioFormat) // PCM = 1

        val numChannels = bb.short
        assertEquals(1.toShort(), numChannels)

        val sampleRate = bb.int
        assertEquals(16000, sampleRate)

        val byteRate = bb.int
        assertEquals(32000, byteRate) // 16000 * 1 * 2

        val blockAlign = bb.short
        assertEquals(2.toShort(), blockAlign) // 1 * 2

        val bitsPerSample = bb.short
        assertEquals(16.toShort(), bitsPerSample)

        // 4. "data" Subchunk
        val dataHeader = ByteArray(4)
        bb.get(dataHeader)
        assertEquals("data", String(dataHeader))

        val subchunk2Size = bb.int
        assertEquals(2000, subchunk2Size)

        // 5. PCM data verification
        for (i in 0 until 2000) {
            assertEquals(pcmData[i], wavBytes[44 + i])
        }
    }

    @Test
    fun testEchoSimilarityGuard() {
        // Identical string -> 1.0
        val simIdentical = ConversationAudioUtils.calculateNormalizedLevenshtein(
            "Hello my friend how are you today",
            "Hello my friend how are you today"
        )
        assertEquals(1.0f, simIdentical, 0.001f)

        // Case & whitespace differences -> 1.0
        val simCaseAndSpaces = ConversationAudioUtils.calculateNormalizedLevenshtein(
            "Bonjour Mon Ami",
            "  bonjour mon ami\n"
        )
        assertEquals(1.0f, simCaseAndSpaces, 0.001f)

        // Slight variation (one plural letter or minor typo) -> > 0.80
        val simSlight = ConversationAudioUtils.calculateNormalizedLevenshtein(
            "Where is the nearest hospital",
            "Where is the nearest hospitals"
        )
        assertTrue("Similarity $simSlight should be > 0.80", simSlight > 0.80f)

        val simSmallTypo = ConversationAudioUtils.calculateNormalizedLevenshtein(
            "Please turn left at the corner",
            "Please turn left on the corner"
        )
        assertTrue("Similarity $simSmallTypo should be > 0.80", simSmallTypo > 0.80f)

        // Different strings -> < 0.50
        val simDifferent = ConversationAudioUtils.calculateNormalizedLevenshtein(
            "Hello my friend",
            "I need to catch the morning train to Paris"
        )
        assertTrue("Similarity $simDifferent should be < 0.50", simDifferent < 0.50f)

        val simCompletelyDifferent = ConversationAudioUtils.calculateNormalizedLevenshtein(
            "Good morning",
            "Unrelated conversation topic entirely"
        )
        assertTrue("Similarity $simCompletelyDifferent should be < 0.50", simCompletelyDifferent < 0.50f)

        // Null / empty handling
        assertEquals(1.0f, ConversationAudioUtils.calculateNormalizedLevenshtein(null, null), 0.001f)
        assertEquals(1.0f, ConversationAudioUtils.calculateNormalizedLevenshtein("", ""), 0.001f)
        assertEquals(0.0f, ConversationAudioUtils.calculateNormalizedLevenshtein("text", null), 0.001f)
        assertEquals(0.0f, ConversationAudioUtils.calculateNormalizedLevenshtein(null, "text"), 0.001f)
    }

    @Test
    fun testParseConversationResponse_validJson() {
        val json = """
            {
              "detected": "src",
              "transcript": "Bonjour, comment allez-vous?",
              "translation": "Hello, how are you?"
            }
        """.trimIndent()

        val result = ConversationAudioUtils.parseConversationResponse(json, "fr", "en")
        assertNotNull(result)
        assertEquals("src", result?.detected)
        assertEquals("Bonjour, comment allez-vous?", result?.transcript)
        assertEquals("Hello, how are you?", result?.translation)
    }

    @Test
    fun testParseConversationResponse_withMarkdownCodeFence() {
        val markdownJson = """
            ```json
            {
              "detected": "tgt",
              "transcript": "I would like a coffee please.",
              "translation": "Je voudrais un café s'il vous plaît."
            }
            ```
        """.trimIndent()

        val result = ConversationAudioUtils.parseConversationResponse(markdownJson, "fr", "en")
        assertNotNull(result)
        assertEquals("tgt", result?.detected)
        assertEquals("I would like a coffee please.", result?.transcript)
        assertEquals("Je voudrais un café s'il vous plaît.", result?.translation)
    }

    @Test
    fun testParseConversationResponse_languageCodeNormalizedToSrcOrTgt() {
        // Model returns language code "fr" instead of literal "src"
        val json = """
            {
              "detected": "fr",
              "transcript": "Merci beaucoup",
              "translation": "Thank you very much"
            }
        """.trimIndent()

        val result = ConversationAudioUtils.parseConversationResponse(json, "fr", "en")
        assertNotNull(result)
        assertEquals("src", result?.detected)
        assertEquals("Merci beaucoup", result?.transcript)
        assertEquals("Thank you very much", result?.translation)

        // Model returns language code "en-US" instead of literal "tgt"
        val jsonEn = """
            {
              "detected": "en-US",
              "transcript": "You're welcome",
              "translation": "De rien"
            }
        """.trimIndent()

        val resultEn = ConversationAudioUtils.parseConversationResponse(jsonEn, "fr", "en")
        assertNotNull(resultEn)
        assertEquals("tgt", resultEn?.detected)
    }

    @Test
    fun testParseConversationResponse_noiseAndOther() {
        val jsonNoise = """
            {
              "detected": "noise",
              "transcript": "[background static]",
              "translation": ""
            }
        """.trimIndent()

        val resultNoise = ConversationAudioUtils.parseConversationResponse(jsonNoise, "fr", "en")
        assertNotNull(resultNoise)
        assertEquals("noise", resultNoise?.detected)

        val jsonOther = """
            {
              "detected": "other",
              "transcript": "Guten Tag",
              "translation": ""
            }
        """.trimIndent()

        val resultOther = ConversationAudioUtils.parseConversationResponse(jsonOther, "fr", "en")
        assertNotNull(resultOther)
        assertEquals("other", resultOther?.detected)
    }

    @Test
    fun testParseConversationResponse_missingFieldsOrMalformed() {
        // Missing "translation"
        val missingField = """
            {
              "detected": "src",
              "transcript": "Bonjour"
            }
        """.trimIndent()
        assertNull(ConversationAudioUtils.parseConversationResponse(missingField, "fr", "en"))

        // Missing "detected"
        val missingDetected = """
            {
              "transcript": "Bonjour",
              "translation": "Hello"
            }
        """.trimIndent()
        assertNull(ConversationAudioUtils.parseConversationResponse(missingDetected, "fr", "en"))

        // Malformed JSON (not an object)
        assertNull(ConversationAudioUtils.parseConversationResponse("not json at all", "fr", "en"))
        assertNull(ConversationAudioUtils.parseConversationResponse("[]", "fr", "en"))
    }
}
