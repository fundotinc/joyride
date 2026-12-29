package inc.`fun`.joyride

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import inc.`fun`.joyride.skydive.NvidiaPhoneTask
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONTokener
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Independent NVIDIA account; no OpenAI session and no microphone/screen sharing in chat(). */
internal object NvidiaCore {
    data class Result(val ok: Boolean, val text: String, val model: String? = null)
    private const val origin = "https://integrate.api.nvidia.com/v1"
    private const val alias = "joyride_nvidia_key_v1"
    private const val maxPrompt = 8000
    private val lock = Any()
    private val active = AtomicReference<Request?>()
    /** A one-use opaque ticket created by the explicit UI gesture, before worker scheduling.
     * Access is under lock; neither a delayed worker nor a duplicate callback creates a new ticket. */
    internal class Reservation internal constructor()
    private var pending: Reservation? = null
    private data class Catalog(val account: String, val time: Long, val ids: Set<String>)
    @Volatile private var cached: Catalog? = null
    @Volatile private var previous: String? = null

    private class Request {
        val cancelled = AtomicBoolean()
        val conn = AtomicReference<HttpURLConnection?>()
        val deadline = System.nanoTime() + 50_000_000_000L
        fun remaining() = ((deadline - System.nanoTime()) / 1_000_000).coerceAtLeast(0)
        fun cancel() { cancelled.set(true); conn.getAndSet(null)?.disconnect() }
        fun check() = kotlin.check(!cancelled.get() && remaining() > 0) { "Request ended" }
    }
    fun reserveRequest(): Reservation = synchronized(lock) {
        invalidateLocked()
        Reservation().also { pending = it }
    }
    private fun invalidateLocked() {
        pending = null
        active.getAndSet(null)?.cancel()
    }
    fun cancel() { synchronized(lock) { invalidateLocked() } }
    internal fun <T> whileReserved(reservation: Reservation, block: () -> T): T? = synchronized(lock) {
        if (pending !== reservation) null else block()
    }
    internal fun <T> consumeReservation(reservation: Reservation, block: () -> T): T? = whileReserved(reservation) {
        pending = null
        block()
    }
    private fun prefs(c: Context) = c.getSharedPreferences("nvidia_secure", Context.MODE_PRIVATE)
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }
    private fun save(c: Context, value: String, name: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val bytes = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        check(prefs(c).edit().putString(name, Base64.encodeToString(bytes, Base64.NO_WRAP)).commit())
    }
    private fun load(c: Context, name: String): String? = runCatching {
        val encoded = prefs(c).getString(name, null) ?: return null
        val bytes = Base64.decode(encoded, Base64.NO_WRAP)
        check(bytes.size >= 28)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)
    }.getOrNull()
    fun hasKey(c: Context): Boolean = synchronized(lock) { !load(c, "key").isNullOrBlank() }
    fun saveKey(c: Context, value: String) { synchronized(lock) {
        val token = value.trim()
        require(token.length in 12..4096 && token.all { it.code in 33..126 }) { "Enter a valid NVIDIA API key." }
        cancel()
        if (load(c, "key") != token) check(prefs(c).edit().remove("chat_history").commit())
        save(c, token, "key"); cached = null; previous = null
    } }
    fun clearKey(c: Context) { synchronized(lock) {
        cancel(); check(prefs(c).edit().remove("key").remove("chat_history").commit()); cached = null; previous = null
    } }
    internal fun sanitizedHistory(raw: JSONArray): JSONArray {
        val valid = mutableListOf<Pair<String, String>>()
        var chars = 0
        for (i in raw.length() - 1 downTo 0) {
            val item = raw.optJSONObject(i) ?: continue
            val role = item.optString("role")
            val text = (item.opt("content") as? String)?.takeIf { it.isNotBlank() } ?: continue
            if (role != "user" && role != "assistant") continue
            val safe = text.take(maxPrompt)
            if (chars + safe.length > 18_000 || valid.size == 20) break
            chars += safe.length; valid.add(role to safe)
        }
        return JSONArray().also { array ->
            valid.asReversed().dropWhile { it.first != "user" }.forEach { (role, text) ->
                array.put(JSONObject().put("role", role).put("content", text))
            }
        }
    }
    fun history(c: Context): JSONArray = synchronized(lock) {
        sanitizedHistory(runCatching { JSONArray(load(c, "chat_history") ?: "[]") }.getOrElse { JSONArray() })
    }
    fun clearHistory(c: Context) { synchronized(lock) {
        cancel(); check(prefs(c).edit().remove("chat_history").commit())
    } }
    private data class Http(val code: Int, val body: JSONObject? = null)
    private fun http(request: Request, token: String, path: String, payload: JSONObject? = null): Http {
        require(path == "/models" || path == "/chat/completions")
        request.check()
        val connection = URL(origin + path).openConnection() as HttpURLConnection
        request.conn.set(connection)
        try {
            request.check()
            connection.instanceFollowRedirects = false
            connection.requestMethod = if (payload == null) "GET" else "POST"
            connection.connectTimeout = minOf(9_000L, request.remaining()).coerceAtLeast(1).toInt()
            connection.readTimeout = minOf(18_000L, request.remaining()).coerceAtLeast(1).toInt()
            connection.setRequestProperty("Authorization", "Bearer " + token)
            connection.setRequestProperty("Accept", "application/json")
            if (payload != null) {
                val bytes = payload.toString().toByteArray(Charsets.UTF_8)
                check(bytes.size <= 1_500_000)
                connection.setRequestProperty("Content-Type", "application/json")
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }
            request.check()
            val code = connection.responseCode
            if (code !in 200..299) return Http(code)
            val out = ByteArrayOutputStream()
            connection.inputStream.use { stream ->
                val buffer = ByteArray(8192)
                while (true) {
                    request.check()
                    val n = stream.read(buffer)
                    if (n < 0) break
                    check(out.size() + n <= 384 * 1024)
                    out.write(buffer, 0, n)
                }
            }
            return Http(code, JSONObject(out.toString("UTF-8")))
        } finally {
            request.conn.compareAndSet(connection, null); connection.disconnect()
        }
    }
    private fun fail(text: String) = Result(false, text)
    private fun run(c: Context, messages: JSONArray, reservation: Reservation,
                    onSuccess: ((String) -> Unit)? = null): Result {
        val started = consumeReservation(reservation) {
            // Key is read ONLY after the UI reservation is still valid and consumed under lock.
            val token = load(c, "key")
            val request = if (token == null) null else Request().also { active.getAndSet(it)?.cancel() }
            token to request
        } ?: return fail("Request stopped.")
        val token = started.first ?: return fail("Save an NVIDIA API key first.")
        val request = started.second ?: return fail("Request stopped.")
        try {
            val hash = MessageDigest.getInstance("SHA-256").digest(token.toByteArray()).joinToString("") { "%02x".format(it) }
            val now = System.nanoTime()
            val existing = cached?.takeIf { it.account == hash && now - it.time < 300_000_000_000L }
            val available = if (existing != null) existing.ids else {
                val catalog = try { http(request, token, "/models") } catch (_: Exception) { null }
                when (catalog?.code) {
                    401, 403 -> return fail("NVIDIA rejected the API key or account access. Check your key.")
                    429 -> return fail("NVIDIA rate limit reached. Wait before trying again.")
                    in 200..299 -> NvidiaRouter.catalog(catalog?.body ?: JSONObject())?.also { cached = Catalog(hash, now, it) }
                    else -> null
                }
            }
            val candidates = NvidiaRouter.attempts(NvidiaRouter.Input.TEXT, available, previous, false)
            if (candidates.isEmpty()) return fail("None of the configured models are listed for this NVIDIA account and input type.")
            var denied = false
            for (candidate in candidates) {
                request.check()
                val body = JSONObject().put("model", candidate.id).put("messages", messages)
                    .put("max_tokens", 1024).put("stream", false)
                val answer = try { http(request, token, "/chat/completions", body) } catch (_: Exception) {
                    if (request.cancelled.get() || request.remaining() == 0L) break
                    continue
                }
                if (answer.code in 200..299) {
                    val text = answer.body?.let(NvidiaRouter::output)
                    if (text.isNullOrBlank()) continue
                    synchronized(lock) {
                        if (active.get() !== request || request.cancelled.get()) return fail("Request stopped.")
                        previous = candidate.id
                        onSuccess?.invoke(text)
                    }
                    return Result(true, text, candidate.id)
                }
                when (NvidiaRouter.failure(answer.code)) {
                    NvidiaRouter.Failure.AUTH -> return fail("NVIDIA rejected this API key. Check your key.")
                    NvidiaRouter.Failure.THROTTLE -> return fail("NVIDIA rate limit reached. Wait before trying again.")
                    NvidiaRouter.Failure.UNAVAILABLE -> { denied = true; cached = null }
                    NvidiaRouter.Failure.STOP -> return fail("NVIDIA returned HTTP " + answer.code + ". No other service was contacted.")
                    NvidiaRouter.Failure.SERVER, NvidiaRouter.Failure.UNSUPPORTED -> Unit
                }
            }
            return if (request.cancelled.get()) fail("Request stopped.") else fail(if (denied)
                "Configured NVIDIA models were unavailable or inaccessible. Check the account catalog."
                else "NVIDIA did not return a usable answer. Check connection and try again.")
        } catch (_: Exception) {
            return fail(if (request.cancelled.get()) "Request stopped." else "NVIDIA request ended before an answer.")
        } finally {
            active.compareAndSet(request, null); request.cancel()
        }
    }

    fun chat(c: Context, prompt: String, reservation: Reservation, remember: Boolean = true): Result {
        val text = prompt.trim()
        if (text.length !in 1..maxPrompt) return fail("Enter a message up to 8000 characters.")
        val snapshot = whileReserved(reservation) { if (remember) history(c) else JSONArray() }
            ?: return fail("Request stopped.")
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content",
            "You are Joyride's NVIDIA chat assistant. Chat cannot operate the phone. Never claim an action was performed. Phone commands require separate explicit user confirmation."))
        for (i in 0 until snapshot.length()) messages.put(snapshot.getJSONObject(i))
        messages.put(JSONObject().put("role", "user").put("content", text))
        val commit: ((String) -> Unit)? = if (remember) { answer ->
            val next = sanitizedHistory(snapshot.put(JSONObject().put("role", "user").put("content", text))
                .put(JSONObject().put("role", "assistant").put("content", answer)))
            runCatching { save(c, next.toString(), "chat_history") }
        } else null
        return run(c, messages, reservation, commit)
    }

    /** Model output is merely a suggestion. The UI must present the parsed action and
     * require a NEW explicit human confirmation. No screen or chat history is included. */
    fun propose(c: Context, prompt: String, reservation: Reservation): Result {
        val text = prompt.trim()
        if (text.length !in 1..maxPrompt) return fail("Enter a phone task up to 8000 characters.")
        val names = NvidiaPhoneTask.App.entries.joinToString(", ") { it.aliases.first() }
        val instructions = "Propose exactly ONE local phone action as a JSON object with one string field command. " +
            "Allowed: open <app> (only " + names + "), home, back, scroll up, scroll down, tap <exact visible label explicitly named by the user>. " +
            "If uncertain, complex, sensitive, or missing a named target use an empty command. Never execute, send, purchase, delete, or ask to change permissions. " +
            "Do not include markdown or any additional fields."
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content", instructions))
            .put(JSONObject().put("role", "user").put("content", text))
        val answer = run(c, messages, reservation)
        if (!answer.ok) return answer
        val command = parseProposal(answer.text)
        if (command.isNullOrBlank() || NvidiaPhoneTask.parse(command) == null)
            return Result(false, "No safe single-step proposal. Specify a supported app or exact on-screen action.", answer.model)
        return Result(true, command, answer.model)
    }

    internal fun parseProposal(raw: String): String? = runCatching {
        val tokener = JSONTokener(raw)
        val json = tokener.nextValue() as? JSONObject ?: return null
        if (tokener.nextClean() != 0.toChar() || json.length() != 1) return null
        val command = (json.opt("command") as? String)?.trim() ?: return null
        command.takeIf { NvidiaPhoneTask.parse(it) != null }
    }.getOrNull()

}
