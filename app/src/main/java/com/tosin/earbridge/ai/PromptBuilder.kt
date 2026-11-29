package com.tosin.earbridge.ai

object AiModels {
    const val DEFAULT_CLOUD_MODEL = "gemini-3.1-flash-lite"
    const val FALLBACK_CLOUD_MODEL = "gemini-3.8-flash"
}

object PromptBuilder {
    fun buildPrompt(
        template: String,
        srcLangName: String,
        tgtLangName: String,
        recentContext: List<String>,
        textToTranslate: String
    ): String {
        val contextFormatted = if (recentContext.isEmpty()) {
            "None"
        } else {
            recentContext.joinToString(" | ")
        }

        return template
            .replace("{SRC}", srcLangName)
            .replace("{TGT}", tgtLangName)
            .replace("{CONTEXT}", contextFormatted)
            .replace("{TEXT}", textToTranslate.trim())
    }

    fun cleanTranslationOutput(raw: String): String {
        var cleaned = raw.trim()

        if (cleaned.equals("<SKIP>", ignoreCase = true) || cleaned.contains("<SKIP>")) {
            return "<SKIP>"
        }

        // Strip markdown code fences if model wrapped in ```
        if (cleaned.startsWith("```") && cleaned.endsWith("```")) {
            cleaned = cleaned.removeSurrounding("```").trim()
            if (cleaned.startsWith("text\n") || cleaned.startsWith("txt\n")) {
                cleaned = cleaned.substringAfter("\n").trim()
            }
        }

        // Strip leading Translation: or Translated: labels
        val prefixes = listOf("Translation:", "Translated:", "Target:", "Output:", "Translated Text:")
        for (prefix in prefixes) {
            if (cleaned.startsWith(prefix, ignoreCase = true)) {
                cleaned = cleaned.substring(prefix.length).trim()
            }
        }

        // Strip surrounding quotes
        if ((cleaned.startsWith("\"") && cleaned.endsWith("\"")) ||
            (cleaned.startsWith("'") && cleaned.endsWith("'")) ||
            (cleaned.startsWith("“") && cleaned.endsWith("”")) ||
            (cleaned.startsWith("«") && cleaned.endsWith("»"))
        ) {
            cleaned = cleaned.substring(1, cleaned.length - 1).trim()
        }

        return cleaned
    }
}
