package inc.`fun`.joyride

import inc.`fun`.joyride.skydive.LiveTools

/** Validated Gemini API configuration. Never hardcode, log, or auto-generate API keys. */
internal data class GeminiConfig(val apiKey: String, val model: String = "") {
    /** Custom single model if set, otherwise the Gemini Live fallback model list. */
    val liveModels: List<String>
        get() = model.takeIf { it.isNotBlank() }?.let(::listOf) ?: LiveTools.DEFAULT_MODELS

    val endpoint: String get() = endpointUrl(model.ifBlank { DEFAULT_MODEL })

    companion object {
        const val DEFAULT_MODEL = "gemini-2.5-flash"
        const val ENDPOINT_HOST = "generativelanguage.googleapis.com"
        private const val API_VERSION = "v1beta"
        private val modelFormat = Regex("[A-Za-z0-9][A-Za-z0-9._-]{1,127}")
        private val unsafeChars = Regex("[\\s\\p{Cntrl}]")

        fun validateApiKey(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.length !in 16..256) return null
            if (unsafeChars.containsMatchIn(trimmed)) return null
            return trimmed
        }

        fun validateModel(raw: String): String? {
            val trimmed = raw.trim()
            if (!modelFormat.matches(trimmed)) return null
            return trimmed
        }

        /** Build the HTTPS endpoint URL without embedding the API key in the query string. */
        fun endpointUrl(model: String): String {
            val safeModel = requireNotNull(validateModel(model)) { "Invalid Gemini model name" }
            return "https://$ENDPOINT_HOST/$API_VERSION/models/$safeModel:generateContent"
        }

        /** Empty model string selects the built-in Gemini Live fallback list. */
        fun create(apiKey: String, model: String = ""): GeminiConfig? {
            val validKey = validateApiKey(apiKey) ?: return null
            val trimmedModel = model.trim()
            if (trimmedModel.isNotEmpty() && validateModel(trimmedModel) == null) return null
            return GeminiConfig(validKey, trimmedModel)
        }
    }
}
