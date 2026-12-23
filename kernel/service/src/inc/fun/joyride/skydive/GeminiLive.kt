package inc.`fun`.joyride.skydive

import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

/**
 * Gemini Live session over WebSocket, authenticated only by the user's own API key.
 * Auto-selects a working Live model by trying built-in Live models and dynamically
 * discovering `bidiGenerateContent`-capable models via `/v1beta/models` (x-goog-api-key header).
 */
internal class GeminiLive(
    private val key: String,
    initialModels: List<String>,
    private val instruction: String,
    private val functions: JSONArray,
    private val silenceDurationMs: Int = 700,
    private val listener: Listener,
) {
    interface Listener {
        fun attempting(model: String) {}
        fun ready()
        fun audio(pcm: ByteArray)
        fun transcript(text: String) {}
        fun interrupted()
        fun toolCall(id: String, name: String, args: JSONObject)
        fun ended(reason: String?)
    }

    private companion object {
        const val WS_URL = "wss://generativelanguage.googleapis.com/ws/" +
            "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        const val MODELS_URL = "https://generativelanguage.googleapis.com/v1beta/models?pageSize=200"
        const val MAX_RECONNECTS = 3
        const val MAX_MODELS_RESPONSE = 512_000
    }

    private data class Attempt(val model: String, val extras: Boolean)

    private val seedModels = initialModels.distinct()

    @Volatile private var socket: GeminiSocket? = null
    @Volatile private var closed = false
    @Volatile var ready = false
        private set
    private var working: Attempt? = null
    val model: String? get() = working?.model
    private var handle: String? = null
    private var reconnects = 0
    private val sender = Executors.newSingleThreadExecutor { Thread(it, "Gemini-send") }

    fun start() { Thread({ loop() }, "Gemini-read").start() }

    private fun discoverLiveModels(): List<String> {
        var connection: HttpsURLConnection? = null
        return try {
            connection = (URL(MODELS_URL).openConnection() as HttpsURLConnection).apply {
                instanceFollowRedirects = false
                useCaches = false
                connectTimeout = 8_000
                readTimeout = 10_000
                requestMethod = "GET"
                setRequestProperty("User-Agent", "Joyride-Android/1")
                setRequestProperty("x-goog-api-key", key)
            }
            val code = connection.responseCode
            if (code / 100 != 2) {
                Log.w("Joyride", "Gemini model discovery returned HTTP $code")
                return emptyList()
            }
            val bytes = connection.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(4096)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (out.size() + n > MAX_MODELS_RESPONSE) break
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
            LiveLogic.extractLiveModels(JSONObject(String(bytes, StandardCharsets.UTF_8)))
        } catch (e: Exception) {
            Log.w("Joyride", "Gemini model discovery failed: ${e.javaClass.simpleName}")
            emptyList()
        } finally {
            connection?.disconnect()
        }
    }

    private fun buildAttempts(models: List<String>): List<Attempt> =
        models.distinct().flatMap { listOf(Attempt(it, true), Attempt(it, false)) }

    private fun loop() {
        var reason: String? = null
        val triedModels = mutableSetOf<String>()
        val queue = ArrayDeque<Attempt>()
        // Discover live bidiGenerateContent models from the API first so we connect on attempt #1
        // instead of burning the handshake timeout on outdated preview model names.
        val discovered = discoverLiveModels()
        if (discovered.isNotEmpty()) {
            Log.i("Joyride", "Discovered Live models: ${discovered.joinToString()}")
            queue.addAll(buildAttempts(discovered))
        }
        val fallback = seedModels.filterNot { it in discovered }
        if (fallback.isNotEmpty()) {
            queue.addAll(buildAttempts(fallback))
        }

        while (!closed) {
            val choice = if (working != null) {
                working!!
            } else {
                queue.removeFirstOrNull() ?: break
            }
            if (working == null) {
                triedModels.add(choice.model)
                listener.attempting(choice.model)
            }
            try {
                val ws = GeminiSocket(WS_URL, "x-goog-api-key", key)
                socket = ws
                ws.send(setup(choice).toString())
                while (!closed) handle(JSONObject(ws.read() ?: break), choice)
                reason = ws.closeReason.takeIf { it.isNotEmpty() }
            } catch (e: Exception) {
                reason = e.message ?: e.javaClass.simpleName
            }
            ready = false
            if (closed) return
            if (working != null) {
                if (handle != null && reconnects < MAX_RECONNECTS) {
                    reconnects++
                    try { Thread.sleep(800) } catch (_: InterruptedException) { return }
                    continue
                }
                break
            }
            Log.w("Joyride", "Gemini attempt ${choice.model} (extras=${choice.extras}) failed: ${reason ?: "closed"}")
            if (LiveLogic.fatal(reason)) break
            try { Thread.sleep(250) } catch (_: InterruptedException) { return }
        }
        if (!closed) listener.ended(LiveLogic.friendly(reason))
    }

    private fun setup(choice: Attempt): JSONObject {
        val body = JSONObject()
            .put("model", "models/${choice.model}")
            .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("AUDIO")))
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", instruction))))
            .put("tools", JSONArray().put(JSONObject().put("functionDeclarations", functions)))
        if (choice.extras) {
            body.put("outputAudioTranscription", JSONObject())
            body.put("realtimeInputConfig", JSONObject()
                .put("automaticActivityDetection", JSONObject().put("silenceDurationMs", silenceDurationMs)))
            body.put("sessionResumption", JSONObject().also { r -> handle?.let { r.put("handle", it) } })
            body.put("contextWindowCompression", JSONObject().put("slidingWindow", JSONObject()))
        }
        return JSONObject().put("setup", body)
    }

    private fun handle(message: JSONObject, choice: Attempt) {
        if (message.has("error")) {
            val err = message.optJSONObject("error")?.optString("message") ?: message.optString("error")
            throw IllegalStateException(err.ifBlank { "Gemini error" })
        }
        if (message.has("setupComplete")) {
            working = choice
            ready = true
            reconnects = 0
            listener.ready()
        }
        message.optJSONObject("sessionResumptionUpdate")?.let { update ->
            if (update.optBoolean("resumable")) {
                update.optString("newHandle").takeIf { it.isNotEmpty() }?.let { handle = it }
            }
        }
        message.optJSONObject("serverContent")?.let { content ->
            if (content.optBoolean("interrupted")) listener.interrupted()
            content.optJSONObject("outputTranscription")?.optString("text")?.takeIf { it.isNotBlank() }?.let {
                listener.transcript(it.trim())
            }
            val parts = content.optJSONObject("modelTurn")?.optJSONArray("parts")
            for (i in 0 until (parts?.length() ?: 0)) {
                val part = parts!!.optJSONObject(i) ?: continue
                val data = part.optJSONObject("inlineData") ?: continue
                val mime = data.optString("mimeType", "audio/pcm")
                if (!mime.startsWith("audio/")) continue
                val payload = data.optString("data", "")
                if (payload.isNotEmpty()) {
                    listener.audio(Base64.decode(payload, Base64.DEFAULT))
                }
            }
        }
        val calls = message.optJSONObject("toolCall")?.optJSONArray("functionCalls") ?: return
        for (i in 0 until calls.length()) {
            val call = calls.getJSONObject(i)
            listener.toolCall(call.optString("id"), call.optString("name"), call.optJSONObject("args") ?: JSONObject())
        }
    }

    private fun send(message: JSONObject) {
        if (closed || sender.isShutdown) return
        sender.execute {
            val ws = socket
            try { if (ws != null && !closed && ready) ws.send(message.toString()) }
            catch (_: Exception) { ws?.close() }
        }
    }

    private fun media(kind: String, mime: String, data: ByteArray, length: Int) = send(
        JSONObject().put("realtimeInput", JSONObject().put(kind, JSONObject()
            .put("mimeType", mime).put("data", Base64.encodeToString(data, 0, length, Base64.NO_WRAP))))
    )

    fun sendAudio(chunk: ByteArray, length: Int) = media("audio", "audio/pcm;rate=16000", chunk, length)

    fun sendImage(jpeg: ByteArray) = media("video", "image/jpeg", jpeg, jpeg.size)

    /** Quietly sends a structured UI node tree context update without triggering an unsolicited turn. */
    fun sendContextText(text: String) = send(
        JSONObject().put(
            "clientContent",
            JSONObject()
                .put(
                    "turns",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("parts", JSONArray().put(JSONObject().put("text", text)))
                    )
                )
                .put("turnComplete", false),
        )
    )

    fun respond(id: String, name: String, result: String) = send(
        JSONObject().put("toolResponse",
            JSONObject().put("functionResponses", JSONArray().put(JSONObject()
                .put("id", id).put("name", name)
                .put("response", JSONObject().put("result", result)))))
    )

    fun close() {
        closed = true
        ready = false
        socket?.close()
        sender.shutdown()
    }
}
