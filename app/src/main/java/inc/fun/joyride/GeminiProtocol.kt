package inc.`fun`.joyride

import org.json.JSONArray
import org.json.JSONObject

/** Pure-JVM Gemini REST generateContent request builder and strict action parser. */
internal object GeminiProtocol {
    const val MAX_TEXT_LENGTH = 8192
    const val MAX_TASK_LENGTH = 8192
    const val MAX_DURATION_MS = 10_000L
    const val MAX_HISTORY_ITEMS = 10

    val ALLOWED_KEYS = setOf(
        "back", "home", "enter", "return", "tab", "backspace", "delete",
        "escape", "esc", "left", "right", "up", "down", "spotlight"
    )

    sealed class Action {
        data class Tap(val x: Int, val y: Int, val reason: String = "") : Action()
        data class LongPress(val x: Int, val y: Int, val reason: String = "") : Action()
        data class Swipe(
            val fromX: Int, val fromY: Int, val toX: Int, val toY: Int,
            val durationMs: Int = 250, val reason: String = ""
        ) : Action()
        data class TypeText(val text: String, val reason: String = "") : Action()
        data class PressKey(val key: String, val reason: String = "") : Action()
        data class Wait(val durationMs: Long, val reason: String = "") : Action()
        data class Done(val summary: String) : Action()
        data class Invalid(val message: String) : Action()
    }

    private fun intSchema(description: String) = JSONObject()
        .put("type", "INTEGER")
        .put("description", description)

    private fun stringSchema(description: String) = JSONObject()
        .put("type", "STRING")
        .put("description", description)

    private fun declaration(name: String, description: String, properties: JSONObject, required: List<String>) =
        JSONObject()
            .put("name", name)
            .put("description", description)
            .put(
                "parameters",
                JSONObject()
                    .put("type", "OBJECT")
                    .put("properties", properties)
                    .put("required", JSONArray(required))
            )

    fun toolDeclarations(): JSONArray = JSONArray()
        .put(
            declaration(
                "tap", "Tap a single point on the current screen image.",
                JSONObject()
                    .put("x", intSchema("Horizontal pixel coordinate inside the screenshot."))
                    .put("y", intSchema("Vertical pixel coordinate inside the screenshot."))
                    .put("reason", stringSchema("Short reason for this tap.")),
                listOf("x", "y")
            )
        )
        .put(
            declaration(
                "long_press", "Press and hold a single point on the current screen image.",
                JSONObject()
                    .put("x", intSchema("Horizontal pixel coordinate inside the screenshot."))
                    .put("y", intSchema("Vertical pixel coordinate inside the screenshot."))
                    .put("reason", stringSchema("Short reason for this long press.")),
                listOf("x", "y")
            )
        )
        .put(
            declaration(
                "swipe", "Swipe or drag from one point to another on the current screen image.",
                JSONObject()
                    .put("from_x", intSchema("Start X pixel."))
                    .put("from_y", intSchema("Start Y pixel."))
                    .put("to_x", intSchema("End X pixel."))
                    .put("to_y", intSchema("End Y pixel."))
                    .put("duration_ms", intSchema("Gesture duration in milliseconds (100-5000)."))
                    .put("reason", stringSchema("Short reason for this swipe.")),
                listOf("from_x", "from_y", "to_x", "to_y")
            )
        )
        .put(
            declaration(
                "type_text", "Type literal text into the focused input field.",
                JSONObject()
                    .put("text", stringSchema("Text to insert."))
                    .put("reason", stringSchema("Short reason for typing.")),
                listOf("text")
            )
        )
        .put(
            declaration(
                "press_key", "Press a supported navigation or editing key.",
                JSONObject()
                    .put("key", stringSchema("One of: back, home, enter, tab, backspace, delete, escape, left, right, up, down, spotlight."))
                    .put("reason", stringSchema("Short reason for pressing this key.")),
                listOf("key")
            )
        )
        .put(
            declaration(
                "wait", "Wait briefly for the screen to finish updating before the next screenshot.",
                JSONObject()
                    .put("duration_ms", intSchema("Milliseconds to wait (100-10000)."))
                    .put("reason", stringSchema("Short reason for waiting.")),
                listOf("duration_ms")
            )
        )
        .put(
            declaration(
                "done", "Finish the task and summarize the result or why it is blocked.",
                JSONObject().put("summary", stringSchema("Brief completion or refusal summary.")),
                listOf("summary")
            )
        )

    fun buildRequest(
        task: String,
        jpegBase64: String,
        width: Int,
        height: Int,
        history: List<String> = emptyList()
    ): JSONObject {
        require(task.isNotBlank() && task.length <= MAX_TASK_LENGTH) { "Invalid task instruction" }
        require(width > 0 && height > 0) { "Invalid frame dimensions" }
        require(jpegBase64.isNotBlank()) { "Missing screenshot data" }

        val systemText = buildString {
            append("You are Joy, an Android device control assistant. ")
            append("The attached screenshot is ${width}x${height} pixels (origin top-left). ")
            append("Choose exactly one tool call for the next step toward the user's task. ")
            append("Never guess or fabricate credentials, change security settings, or bypass permission prompts; ")
            append("if user action or approval is required, call done with a clear explanation.")
        }

        val promptText = buildString {
            append("Task: ").append(task.trim())
            val recent = history.takeLast(MAX_HISTORY_ITEMS)
            if (recent.isNotEmpty()) {
                append("\nRecent steps:\n")
                recent.forEachIndexed { idx, step ->
                    append("${idx + 1}. ").append(step).append('\n')
                }
            }
        }

        val parts = JSONArray()
            .put(JSONObject().put("text", promptText))
            .put(
                JSONObject().put(
                    "inlineData",
                    JSONObject().put("mimeType", "image/jpeg").put("data", jpegBase64)
                )
            )

        return JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemText))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put("tools", JSONArray().put(JSONObject().put("functionDeclarations", toolDeclarations())))
            .put(
                "toolConfig",
                JSONObject().put(
                    "functionCallingConfig",
                    JSONObject().put("mode", "ANY")
                )
            )
            .put("generationConfig", JSONObject().put("temperature", 0.1))
    }

    private fun readInt(args: JSONObject, key: String): Int? {
        if (!args.has(key) || args.isNull(key)) return null
        val value = args.opt(key)
        return when (value) {
            is Int -> value
            is Long -> if (value in Int.MIN_VALUE..Int.MAX_VALUE) value.toInt() else null
            is Double -> if (value.isFinite() && value % 1.0 == 0.0 && value in Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble()) value.toInt() else null
            else -> null
        }
    }

    private fun inBounds(x: Int, y: Int, width: Int, height: Int) =
        x in 0 until width && y in 0 until height

    fun parseResponse(body: JSONObject, width: Int, height: Int): Action {
        if (width <= 0 || height <= 0) return Action.Invalid("Invalid frame dimensions")
        val candidates = body.optJSONArray("candidates") ?: return Action.Invalid("No candidates in Gemini response")
        if (candidates.length() == 0) return Action.Invalid("Empty candidates in Gemini response")
        val content = candidates.optJSONObject(0)?.optJSONObject("content")
            ?: return Action.Invalid("Missing candidate content")
        val parts = content.optJSONArray("parts") ?: return Action.Invalid("Missing content parts")

        var fallbackText: String? = null
        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            val call = part.optJSONObject("functionCall")
            if (call != null) return parseFunctionCall(call, width, height)
            if (fallbackText == null && part.has("text")) {
                val text = part.optString("text", "").trim()
                if (text.isNotEmpty()) fallbackText = text
            }
        }
        return if (fallbackText != null) Action.Done(fallbackText.take(MAX_TEXT_LENGTH))
        else Action.Invalid("No action returned by Gemini")
    }

    private fun parseFunctionCall(call: JSONObject, width: Int, height: Int): Action {
        val name = call.optString("name", "")
        val args = call.optJSONObject("args") ?: JSONObject()
        val reason = args.optString("reason", "").take(256)
        return when (name) {
            "tap" -> {
                val x = readInt(args, "x") ?: return Action.Invalid("Missing tap x")
                val y = readInt(args, "y") ?: return Action.Invalid("Missing tap y")
                if (!inBounds(x, y, width, height)) Action.Invalid("Tap outside picture")
                else Action.Tap(x, y, reason)
            }
            "long_press" -> {
                val x = readInt(args, "x") ?: return Action.Invalid("Missing long_press x")
                val y = readInt(args, "y") ?: return Action.Invalid("Missing long_press y")
                if (!inBounds(x, y, width, height)) Action.Invalid("Long press outside picture")
                else Action.LongPress(x, y, reason)
            }
            "swipe" -> {
                val fx = readInt(args, "from_x") ?: return Action.Invalid("Missing swipe from_x")
                val fy = readInt(args, "from_y") ?: return Action.Invalid("Missing swipe from_y")
                val tx = readInt(args, "to_x") ?: return Action.Invalid("Missing swipe to_x")
                val ty = readInt(args, "to_y") ?: return Action.Invalid("Missing swipe to_y")
                if (!inBounds(fx, fy, width, height) || !inBounds(tx, ty, width, height))
                    return Action.Invalid("Swipe outside picture")
                val duration = (readInt(args, "duration_ms") ?: 250).coerceIn(100, 5000)
                Action.Swipe(fx, fy, tx, ty, duration, reason)
            }
            "type_text" -> {
                val text = args.opt("text") as? String ?: return Action.Invalid("Missing text")
                if (text.isEmpty() || text.length > MAX_TEXT_LENGTH) Action.Invalid("Invalid text length")
                else Action.TypeText(text, reason)
            }
            "press_key" -> {
                val key = (args.opt("key") as? String)?.trim()?.lowercase()
                    ?: return Action.Invalid("Missing key")
                if (key !in ALLOWED_KEYS) Action.Invalid("Unsupported key")
                else Action.PressKey(key, reason)
            }
            "wait" -> {
                val ms = readInt(args, "duration_ms")?.toLong() ?: return Action.Invalid("Missing duration_ms")
                if (ms !in 0L..MAX_DURATION_MS) Action.Invalid("Invalid wait duration")
                else Action.Wait(ms, reason)
            }
            "done" -> {
                val summary = args.optString("summary", "Done").trim().ifEmpty { "Done" }
                Action.Done(summary.take(MAX_TEXT_LENGTH))
            }
            else -> Action.Invalid("Unsupported Gemini tool")
        }
    }

    /** Map a validated Gemini action into Joyride's control dispatch contract. */
    fun toDispatch(action: Action): Pair<String, JSONObject>? = when (action) {
        is Action.Tap -> "click" to JSONObject()
            .put("x", action.x).put("y", action.y).put("mouse_button", "left")
        is Action.LongPress -> "click" to JSONObject()
            .put("x", action.x).put("y", action.y).put("mouse_button", "right")
        is Action.Swipe -> "drag" to JSONObject()
            .put("from_x", action.fromX).put("from_y", action.fromY)
            .put("to_x", action.toX).put("to_y", action.toY)
            .put("duration_ms", action.durationMs)
        is Action.TypeText -> "type_text" to JSONObject().put("text", action.text)
        is Action.PressKey -> "press_key" to JSONObject().put("key", action.key)
        is Action.Wait, is Action.Done, is Action.Invalid -> null
    }
}
