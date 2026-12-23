package inc.`fun`.joyride

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GeminiProtocolTest {
    @Test fun configValidatesApiKeyAndModelWithoutPuttingKeyInUrl() {
        val key = "AIzaSyExampleKey_1234567890"
        val config = GeminiConfig.create(key, "gemini-2.5-flash")
        assertNotNull(config)
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent",
            config!!.endpoint
        )
        assertFalse(config.endpoint.contains(key))
        assertFalse(config.endpoint.contains("key="))

        assertNull(GeminiConfig.create("short", "gemini-2.5-flash"))
        assertNull(GeminiConfig.create("bad key with spaces 123456", "gemini-2.5-flash"))
        assertNull(GeminiConfig.create("AIzaSyValidKey\r\nInjected: 1", "gemini-2.5-flash"))
        assertNull(GeminiConfig.create(key, "../evil?x=1"))
        assertNull(GeminiConfig.create(key, "gemini/2.5"))

        val auto = GeminiConfig.create(key, "")
        assertNotNull(auto)
        assertEquals(inc.`fun`.joyride.skydive.LiveTools.DEFAULT_MODELS, auto!!.liveModels)
        assertEquals(listOf("gemini-3.1-flash-live-preview"), GeminiConfig.create(key, "gemini-3.1-flash-live-preview")!!.liveModels)
    }

    @Test fun requestIncludesTaskScreenshotToolsAndBoundedHistory() {
        val history = (1..15).map { "step-$it" }
        val req = GeminiProtocol.buildRequest("Open Settings", "AQID", 540, 1200, history)
        val contents = req.getJSONArray("contents")
        val parts = contents.getJSONObject(0).getJSONArray("parts")
        val text = parts.getJSONObject(0).getString("text")
        assertTrue(text.contains("Open Settings"))
        assertFalse(text.contains("step-1\n"))
        assertTrue(text.contains("step-15"))

        val inline = parts.getJSONObject(1).getJSONObject("inlineData")
        assertEquals("image/jpeg", inline.getString("mimeType"))
        assertEquals("AQID", inline.getString("data"))

        val decls = req.getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations")
        val names = (0 until decls.length()).map { decls.getJSONObject(it).getString("name") }.toSet()
        assertEquals(setOf("tap", "long_press", "swipe", "type_text", "press_key", "wait", "done"), names)
        assertEquals("ANY", req.getJSONObject("toolConfig").getJSONObject("functionCallingConfig").getString("mode"))
    }

    private fun responseWithCall(name: String, args: JSONObject): JSONObject = JSONObject().put(
        "candidates", JSONArray().put(
            JSONObject().put(
                "content", JSONObject().put(
                    "parts", JSONArray().put(
                        JSONObject().put("functionCall", JSONObject().put("name", name).put("args", args))
                    )
                )
            )
        )
    )

    @Test fun parsesValidActionsAndMapsToDispatchContract() {
        val tap = GeminiProtocol.parseResponse(
            responseWithCall("tap", JSONObject().put("x", 120).put("y", 340).put("reason", "button")),
            540, 1200
        )
        assertEquals(GeminiProtocol.Action.Tap(120, 340, "button"), tap)
        val (tapMethod, tapParams) = GeminiProtocol.toDispatch(tap)!!
        assertEquals("click", tapMethod)
        assertEquals(120, tapParams.getInt("x"))
        assertEquals(340, tapParams.getInt("y"))
        assertEquals("left", tapParams.getString("mouse_button"))

        val lp = GeminiProtocol.parseResponse(
            responseWithCall("long_press", JSONObject().put("x", 10).put("y", 20)),
            540, 1200
        )
        assertEquals("right", GeminiProtocol.toDispatch(lp)!!.second.getString("mouse_button"))

        val swipe = GeminiProtocol.parseResponse(
            responseWithCall(
                "swipe",
                JSONObject().put("from_x", 50).put("from_y", 900).put("to_x", 50).put("to_y", 200).put("duration_ms", 300)
            ),
            540, 1200
        )
        assertEquals(GeminiProtocol.Action.Swipe(50, 900, 50, 200, 300), swipe)
        assertEquals("drag", GeminiProtocol.toDispatch(swipe)!!.first)

        val typed = GeminiProtocol.parseResponse(
            responseWithCall("type_text", JSONObject().put("text", "hello")),
            540, 1200
        )
        assertEquals("type_text", GeminiProtocol.toDispatch(typed)!!.first)

        val key = GeminiProtocol.parseResponse(
            responseWithCall("press_key", JSONObject().put("key", "BACK")),
            540, 1200
        )
        assertEquals(GeminiProtocol.Action.PressKey("back"), key)

        val wait = GeminiProtocol.parseResponse(
            responseWithCall("wait", JSONObject().put("duration_ms", 500)),
            540, 1200
        )
        assertEquals(GeminiProtocol.Action.Wait(500L), wait)
        assertNull(GeminiProtocol.toDispatch(wait))

        val done = GeminiProtocol.parseResponse(
            responseWithCall("done", JSONObject().put("summary", "All set")),
            540, 1200
        )
        assertEquals(GeminiProtocol.Action.Done("All set"), done)
    }

    @Test fun rejectsOutOfBoundsUnsupportedAndMalformedResponses() {
        val cases = listOf(
            responseWithCall("tap", JSONObject().put("x", 540).put("y", 10)),
            responseWithCall("tap", JSONObject().put("x", -1).put("y", 10)),
            responseWithCall("tap", JSONObject().put("x", 10.5).put("y", 10)),
            responseWithCall("swipe", JSONObject().put("from_x", 0).put("from_y", 0).put("to_x", 1000).put("to_y", 0)),
            responseWithCall("type_text", JSONObject().put("text", "")),
            responseWithCall("press_key", JSONObject().put("key", "power")),
            responseWithCall("wait", JSONObject().put("duration_ms", 99_999)),
            responseWithCall("shell_exec", JSONObject().put("cmd", "rm -rf /")),
            JSONObject(),
        )
        for (body in cases) {
            assertTrue(
                "Expected Invalid for $body",
                GeminiProtocol.parseResponse(body, 540, 1200) is GeminiProtocol.Action.Invalid
            )
        }
    }

    @Test fun errorCategoriesNeverExposeRawPayload() {
        assertEquals("auth", GeminiClient.classifyError(401))
        assertEquals("auth", GeminiClient.classifyError(403))
        assertEquals("model_not_found", GeminiClient.classifyError(404))
        assertEquals("rate_limit", GeminiClient.classifyError(429))
        assertEquals("server_error", GeminiClient.classifyError(503))
    }
}
