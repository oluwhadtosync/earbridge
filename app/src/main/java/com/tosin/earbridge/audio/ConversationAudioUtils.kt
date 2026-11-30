package com.tosin.earbridge.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

data class ConversationResult(
    val detected: String,
    val transcript: String,
    val translation: String
)

object ConversationAudioUtils {

    /**
     * Builds a standard 44-byte RIFF/WAV header for 16-bit mono PCM audio data in memory.
     */
    fun buildWavBytes(
        pcmData: ByteArray,
        sampleRate: Int = 16000,
        numChannels: Short = 1,
        bitsPerSample: Short = 16
    ): ByteArray {
        val totalAudioLen = pcmData.size
        val totalDataLen = totalAudioLen + 36
        val byteRate = sampleRate * numChannels * (bitsPerSample / 8)
        val blockAlign = (numChannels * (bitsPerSample / 8)).toShort()

        val header = ByteArray(44)
        val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)

        // RIFF chunk descriptor
        bb.put('R'.code.toByte())
        bb.put('I'.code.toByte())
        bb.put('F'.code.toByte())
        bb.put('F'.code.toByte())
        bb.putInt(totalDataLen)
        bb.put('W'.code.toByte())
        bb.put('A'.code.toByte())
        bb.put('V'.code.toByte())
        bb.put('E'.code.toByte())

        // "fmt " subchunk
        bb.put('f'.code.toByte())
        bb.put('m'.code.toByte())
        bb.put('t'.code.toByte())
        bb.put(' '.code.toByte())
        bb.putInt(16) // Subchunk1Size for PCM
        bb.putShort(1) // AudioFormat 1 = PCM
        bb.putShort(numChannels)
        bb.putInt(sampleRate)
        bb.putInt(byteRate)
        bb.putShort(blockAlign)
        bb.putShort(bitsPerSample)

        // "data" subchunk
        bb.put('d'.code.toByte())
        bb.put('a'.code.toByte())
        bb.put('t'.code.toByte())
        bb.put('a'.code.toByte())
        bb.putInt(totalAudioLen)

        val wav = ByteArray(44 + totalAudioLen)
        System.arraycopy(header, 0, wav, 0, 44)
        System.arraycopy(pcmData, 0, wav, 44, totalAudioLen)
        return wav
    }

    /**
     * Calculates normalized Levenshtein similarity between two strings in [0.0, 1.0].
     * 1.0 means identical, 0.0 means completely different.
     */
    fun calculateNormalizedLevenshtein(s1: String?, s2: String?): Float {
        val str1 = s1?.trim()?.lowercase() ?: ""
        val str2 = s2?.trim()?.lowercase() ?: ""

        if (str1.isEmpty() && str2.isEmpty()) return 1.0f
        if (str1.isEmpty() || str2.isEmpty()) return 0.0f
        if (str1 == str2) return 1.0f

        val len1 = str1.length
        val len2 = str2.length

        var prev = IntArray(len2 + 1) { it }
        var curr = IntArray(len2 + 1)

        for (i in 1..len1) {
            curr[0] = i
            val c1 = str1[i - 1]
            for (j in 1..len2) {
                val c2 = str2[j - 1]
                val cost = if (c1 == c2) 0 else 1
                curr[j] = min(
                    min(curr[j - 1] + 1, prev[j] + 1),
                    prev[j - 1] + cost
                )
            }
            val temp = prev
            prev = curr
            curr = temp
        }

        val distance = prev[len2]
        val maxLen = max(len1, len2)
        return (1.0f - (distance.toFloat() / maxLen.toFloat())).coerceIn(0.0f, 1.0f)
    }

    /**
     * Parses the JSON response from Gemini Conversation mode into [ConversationResult].
     * Handles surrounding whitespace/markdown code blocks, escapes, and returns null on malformed JSON.
     */
    fun parseConversationResponse(
        jsonText: String,
        srcCode: String,
        tgtCode: String
    ): ConversationResult? {
        val clean = jsonText.trim()
            .removePrefix("```json")
            .removePrefix("```JSON")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()

        if (!clean.startsWith("{") || !clean.endsWith("}")) {
            return null
        }

        fun extractField(fieldName: String): String? {
            val pattern = Regex("""\"$fieldName\"\s*:\s*\"((?:[^"\\]|\\.)*)\"""")
            val match = pattern.find(clean) ?: return null
            val raw = match.groupValues[1]
            return unescapeJsonString(raw)
        }

        val detectedRaw = extractField("detected")?.trim() ?: return null
        val transcript = extractField("transcript")?.trim() ?: return null
        val translation = extractField("translation")?.trim() ?: return null

        val cleanSrc = srcCode.lowercase().trim().substringBefore("-").substringBefore("_")
        val cleanTgt = tgtCode.lowercase().trim().substringBefore("-").substringBefore("_")
        val cleanDetected = detectedRaw.lowercase().trim().substringBefore("-").substringBefore("_")

        val normalizedDetected = when {
            detectedRaw.equals("src", ignoreCase = true) || cleanDetected == cleanSrc || detectedRaw.equals(srcCode, ignoreCase = true) -> "src"
            detectedRaw.equals("tgt", ignoreCase = true) || cleanDetected == cleanTgt || detectedRaw.equals(tgtCode, ignoreCase = true) -> "tgt"
            detectedRaw.equals("noise", ignoreCase = true) -> "noise"
            detectedRaw.equals("other", ignoreCase = true) -> "other"
            else -> detectedRaw
        }

        return ConversationResult(
            detected = normalizedDetected,
            transcript = transcript,
            translation = translation
        )
    }

    private fun unescapeJsonString(str: String): String {
        return str.replace("\\\"", "\"")
            .replace("\\\\", "\\")
            .replace("\\n", "\n")
            .replace("\\r", "\r")
            .replace("\\t", "\t")
    }
}
