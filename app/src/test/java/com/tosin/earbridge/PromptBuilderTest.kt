package com.tosin.earbridge

import com.tosin.earbridge.ai.PromptBuilder
import org.junit.Assert.assertEquals
import org.junit.Test

class PromptBuilderTest {

    private val template = "You are a live speech interpreter. Translate the SPEECH from {SRC} to {TGT}.\n" +
            "Recent context: {CONTEXT}\n" +
            "SPEECH: {TEXT}"

    @Test
    fun testBuildPrompt_withContext() {
        val prompt = PromptBuilder.buildPrompt(
            template = template,
            srcLangName = "French",
            tgtLangName = "English",
            recentContext = listOf("Bonjour", "Comment ça va?"),
            textToTranslate = "Je vais bien, merci."
        )

        val expected = "You are a live speech interpreter. Translate the SPEECH from French to English.\n" +
                "Recent context: Bonjour | Comment ça va?\n" +
                "SPEECH: Je vais bien, merci."

        assertEquals(expected, prompt)
    }

    @Test
    fun testBuildPrompt_withoutContext() {
        val prompt = PromptBuilder.buildPrompt(
            template = template,
            srcLangName = "Yoruba",
            tgtLangName = "English",
            recentContext = emptyList(),
            textToTranslate = "Bawo ni o ṣe wa?"
        )

        val expected = "You are a live speech interpreter. Translate the SPEECH from Yoruba to English.\n" +
                "Recent context: None\n" +
                "SPEECH: Bawo ni o ṣe wa?"

        assertEquals(expected, prompt)
    }

    @Test
    fun testCleanTranslationOutput_stripQuotes() {
        assertEquals("Hello world", PromptBuilder.cleanTranslationOutput("\"Hello world\""))
        assertEquals("Good morning", PromptBuilder.cleanTranslationOutput("'Good morning'"))
        assertEquals("Bonjour", PromptBuilder.cleanTranslationOutput("“Bonjour”"))
        assertEquals("Hola", PromptBuilder.cleanTranslationOutput("«Hola»"))
    }

    @Test
    fun testCleanTranslationOutput_stripPrefixes() {
        assertEquals("How are you?", PromptBuilder.cleanTranslationOutput("Translation: How are you?"))
        assertEquals("I am fine", PromptBuilder.cleanTranslationOutput("Translated: I am fine"))
        assertEquals("Thank you", PromptBuilder.cleanTranslationOutput("Output: Thank you"))
        assertEquals("See you tomorrow", PromptBuilder.cleanTranslationOutput("Target: See you tomorrow"))
    }

    @Test
    fun testCleanTranslationOutput_stripCodeBlocks() {
        val raw = "```text\nWhere is the station?\n```"
        assertEquals("Where is the station?", PromptBuilder.cleanTranslationOutput(raw))
    }

    @Test
    fun testCleanTranslationOutput_combined() {
        val raw = "Translation: \"Bawo ni o ṣe wa?\""
        assertEquals("Bawo ni o ṣe wa?", PromptBuilder.cleanTranslationOutput(raw))
    }

    @Test
    fun testCleanTranslationOutput_skipToken() {
        assertEquals("<SKIP>", PromptBuilder.cleanTranslationOutput("<SKIP>"))
        assertEquals("<SKIP>", PromptBuilder.cleanTranslationOutput("<SKIP> "))
        assertEquals("<SKIP>", PromptBuilder.cleanTranslationOutput("Translation: <SKIP>"))
        assertEquals("<SKIP>", PromptBuilder.cleanTranslationOutput("```\n<SKIP>\n```"))
    }
}
