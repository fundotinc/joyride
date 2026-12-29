package inc.`fun`.joyride

import org.json.JSONArray
import org.json.JSONObject

internal object NvidiaRouter {
    enum class Input { TEXT, IMAGE }
    data class Candidate(val id: String, val image: Boolean = false)
    val requested = listOf(
        Candidate("minimaxai/minimax-m3.1-flash"),
        Candidate("nvidia/nemotron-3.5-lightning-30b-a3b"),
        Candidate("z-ai/glm-5.3-flash"), Candidate("poolside/laguna-xs-2.1"),
        Candidate("thinkingmachines/inkling-2-mini"), Candidate("thinkingmachines/inkling-2-small"),
        Candidate("nvidia/nemotron-3.5-super-vl-120b-a12b", true),
        Candidate("nvidia/nemotron-3-nano-omni-30b-a3b-reasoning", true),
        Candidate("moonshotai/kimi-k3.1-pro"), Candidate("stepfun-ai/step-5-preview"),
        Candidate("nvidia/nemotron-3-ultra-550b-a55b"),
    )
    enum class Failure { AUTH, THROTTLE, UNAVAILABLE, SERVER, UNSUPPORTED, STOP }
    fun failure(code: Int) = when (code) {
        401, 403 -> Failure.AUTH
        429 -> Failure.THROTTLE // Hosted quota may be shared: do not hammer alternate models.
        404, 410 -> Failure.UNAVAILABLE
        408, 425, 500, 502, 503, 504 -> Failure.SERVER
        400, 415, 422 -> Failure.UNSUPPORTED
        else -> Failure.STOP
    }
    fun catalog(raw: JSONObject): Set<String>? {
        val data = raw.optJSONArray("data") ?: return null
        return (0 until data.length()).mapNotNull { (data.optJSONObject(it)?.opt("id") as? String)?.takeIf { s -> s.isNotBlank() } }.toSet()
    }
    fun ordered(input: Input, catalog: Set<String>?, previous: String?): List<Candidate> =
        requested.filter { (input == Input.TEXT || it.image) && (catalog == null || it.id in catalog) }
            .sortedBy { if (input == Input.TEXT && it.id == previous) -1 else 0 }
    fun attempts(input: Input, catalog: Set<String>?, previous: String?, privateContent: Boolean): List<Candidate> =
        ordered(input, catalog, previous).let { if (privateContent || input == Input.IMAGE) it.take(1) else it }
    fun output(raw: JSONObject): String? {
        val content = raw.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.opt("content")
        val answer = when (content) {
            is String -> content
            is JSONArray -> (0 until content.length()).mapNotNull { content.optJSONObject(it)?.opt("text") as? String }.joinToString("")
            else -> ""
        }
        val clean = answer.replace(Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL), "").trim()
        if ("<think>" in clean || clean.startsWith("</think>")) return null
        return clean.takeIf { it.isNotBlank() }
    }
}
