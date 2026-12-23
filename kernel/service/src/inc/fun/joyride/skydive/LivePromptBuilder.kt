package inc.`fun`.joyride.skydive

/**
 * Modular prompt hook builder (inspired by Operit's prompt pipeline).
 * Combines base Joy instructions, user's custom AI prompt, preferred speech language,
 * and the learned fast-path action dictionary.
 */
internal object LivePromptBuilder {
    const val MAX_CUSTOM_PROMPT_CHARS = 1_500

    fun sanitizeCustomPrompt(raw: String?): String {
        val cleaned = raw.orEmpty()
            .replace(Regex("[\\p{Cntrl}&&[^\\n\\t]]"), "")
            .trim()
        return if (cleaned.length > MAX_CUSTOM_PROMPT_CHARS) cleaned.take(MAX_CUSTOM_PROMPT_CHARS) else cleaned
    }

    fun build(
        baseInstruction: String,
        customPrompt: String = "",
        learnedDictionary: String = "",
        speechLanguageTag: String = "",
    ): String = buildString {
        append(baseInstruction.trim())
        if (speechLanguageTag.isNotBlank()) {
            append("\n\nVOICE_LANGUAGE_PREFERENCE: Prefer understanding and replying in ")
            append(speechLanguageTag.trim())
            append(". Do not switch languages unexpectedly mid-conversation.")
        }
        val custom = sanitizeCustomPrompt(customPrompt)
        if (custom.isNotEmpty()) {
            append("\n\nUSER_CUSTOM_INSTRUCTIONS:\n")
            append(custom)
        }
        val dict = learnedDictionary.trim()
        if (dict.isNotEmpty()) {
            append("\n\n")
            append(dict)
        }
    }
}
