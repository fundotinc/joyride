package inc.`fun`.joyride

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import java.nio.charset.StandardCharsets
import javax.net.ssl.HttpsURLConnection

/** HTTPS client for the Gemini generateContent API. Sends the API key only via header. */
internal class GeminiClient(
    private val config: GeminiConfig,
    private val timeoutMs: Int = 20_000,
) {
    class Status(val code: Int, val category: String) : IOException("Gemini HTTP $code $category".trimEnd())

    fun nextAction(
        task: String,
        jpegBase64: String,
        width: Int,
        height: Int,
        history: List<String> = emptyList(),
    ): GeminiProtocol.Action {
        val body = GeminiProtocol.buildRequest(task, jpegBase64, width, height, history)
            .toString()
            .toByteArray(StandardCharsets.UTF_8)
        val connection = (URL(config.endpoint).openConnection() as HttpsURLConnection)
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = timeoutMs.coerceAtLeast(1_000)
            connection.readTimeout = timeoutMs.coerceAtLeast(1_000)
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(body.size)
            connection.setRequestProperty("User-Agent", "Joyride-Android/1")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("x-goog-api-key", config.apiKey)
            connection.outputStream.use { it.write(body) }
            val status = connection.responseCode
            if (status / 100 != 2) {
                throw Status(status, classifyError(status))
            }
            val responseBytes = connection.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(4096)
                while (true) {
                    val read = input.read(buf)
                    if (read < 0) break
                    if (out.size() + read > MAX_RESPONSE_BYTES) throw IOException("Oversized Gemini response")
                    out.write(buf, 0, read)
                }
                out.toByteArray()
            }
            val json = JSONObject(String(responseBytes, StandardCharsets.UTF_8))
            return GeminiProtocol.parseResponse(json, width, height)
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private const val MAX_RESPONSE_BYTES = 262_144

        // Emit only safe local category constants; never forward raw API error bodies.
        internal fun classifyError(code: Int): String = when (code) {
            400 -> "invalid_request"
            401, 403 -> "auth"
            404 -> "model_not_found"
            429 -> "rate_limit"
            in 500..599 -> "server_error"
            else -> ""
        }
    }
}
