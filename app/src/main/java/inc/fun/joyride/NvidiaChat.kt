package inc.`fun`.joyride

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.view.ViewGroup
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.concurrent.thread

/** Independent text chat; this component never operates the phone. */
internal object NvidiaChat {
    private const val alias = "joyride_nvidia_key_v1"
    private val models = listOf(
        "minimaxai/minimax-m3.1-flash", "nvidia/nemotron-3.5-super-vl-120b-a12b",
        "z-ai/glm-5.3-flash", "moonshotai/kimi-k3.1-pro", "thinkingmachines/inkling-2-mini",
        "thinkingmachines/inkling-2-small", "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning",
        "stepfun-ai/step-5-preview", "nvidia/nemotron-3-ultra-550b-a55b",
        "nvidia/nemotron-3.5-lightning-30b-a3b", "poolside/laguna-xs-2.1")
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
    private fun save(c: Context, value: String, name: String = "key") {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val bytes = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        check(prefs(c).edit().putString(name, Base64.encodeToString(bytes, Base64.NO_WRAP)).commit())
    }
    private fun load(c: Context, name: String = "key"): String? = runCatching {
        val bytes = Base64.decode(prefs(c).getString(name, null) ?: return null, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)
    }.getOrNull()
    private fun send(token: String, model: String, messages: JSONArray): Pair<Int, String?> {
        val conn = URL("https://integrate.api.nvidia.com/v1/chat/completions").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"; conn.connectTimeout = 12000; conn.readTimeout = 45000
            conn.doOutput = true; conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Content-Type", "application/json")
            val payload = JSONObject().put("model", model).put("messages", messages).put("max_tokens", 512).put("stream", false)
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) return code to null
            val result = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            return code to result.getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content").takeIf { it.isNotBlank() }
        } finally { conn.disconnect() }
    }
    fun settings(a: Activity, onConnected: (() -> Unit)? = null) {
        val input = EditText(a).apply { hint = "NVIDIA API key"; inputType = 129; setSingleLine() }
        val status = TextView(a).apply { text = "Test the key before saving. Your key stays on this device." }
        val layout = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 16, 32, 0); addView(input); addView(status) }
        val dialog = AlertDialog.Builder(a).setTitle("NVIDIA NIM").setView(layout)
            .setNegativeButton("Cancel", null).setPositiveButton("Test and save", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val token = input.text.toString().trim()
                if (token.isBlank()) { status.text = "Enter an API key."; return@setOnClickListener }
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
                status.text = "Testing connection…"
                thread {
                    val result = runCatching {
                        val message = JSONArray().put(JSONObject().put("role", "user").put("content", "Reply OK"))
                        var last: Pair<Int, String?> = 0 to null
                        for (model in models.take(3)) {
                            last = send(token, model, message)
                            if (last.first in 200..299 && !last.second.isNullOrBlank()) break
                            if (last.first == 401) break
                        }
                        last
                    }
                    a.runOnUiThread {
                        if (a.isFinishing || a.isDestroyed || !dialog.isShowing) return@runOnUiThread
                        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true
                        val pair = result.getOrNull()
                        if (pair?.first in 200..299 && !pair?.second.isNullOrBlank()) {
                            if (runCatching { save(a, token) }.isSuccess) { input.text.clear(); dialog.dismiss(); Toast.makeText(a, "NVIDIA connected", Toast.LENGTH_SHORT).show(); onConnected?.invoke() }
                            else status.text = "Could not securely save key."
                        } else status.text = when (pair?.first) { 401, 403 -> "Key not accepted or access denied."; 429 -> "Rate limit reached. Try again later."; else -> "Connection test failed. Check internet or model availability." }
                    }
                }
            }
        }
        dialog.show()
    }
    fun open(a: Activity) {
        val token = load(a) ?: return settings(a) { open(a) }
        val history = runCatching { JSONArray(load(a, "chat_history") ?: "[]") }.getOrElse { JSONArray() }
        val transcript = TextView(a).apply {
            text = "Text chat only — phone control is not enabled. Chat is saved on this device.\n\n"
            for (i in 0 until history.length()) {
                val item = history.optJSONObject(i) ?: continue
                append((if (item.optString("role") == "user") "You: " else "AI: ") + item.optString("content") + "\n\n")
            }
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(a).apply { addView(transcript) }
        val input = EditText(a).apply { hint = "Ask AI" }
        val sendButton = Button(a).apply { text = "Send" }
        val layout = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 8, 24, 8); addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)); addView(input); addView(sendButton) }
        val dialog = AlertDialog.Builder(a).setTitle("Ask AI · NVIDIA").setView(layout).setNegativeButton("Close", null)
            .setNeutralButton("Clear chat") { _, _ -> prefs(a).edit().remove("chat_history").apply() }.create()
        sendButton.setOnClickListener {
            val text = input.text.toString().trim()
            if (text.isNotEmpty()) {
                input.text.clear(); transcript.append("You: $text\n\n"); sendButton.isEnabled = false
                val snapshot = JSONArray(history.toString()).put(JSONObject().put("role", "user").put("content", text))
                thread {
                    var answer: String? = null
                    var used = ""
                    for (model in models.take(4)) {
                        val result = runCatching { send(token, model, snapshot) }.getOrNull()
                        if (result?.first in 200..299 && !result?.second.isNullOrBlank()) { answer = result?.second; used = model; break }
                        if (result?.first == 401 || result?.first == 403) break
                    }
                    val response = answer
                    a.runOnUiThread {
                        if (!dialog.isShowing || a.isFinishing || a.isDestroyed) return@runOnUiThread
                        if (response == null) transcript.append("Could not get a response. Check connection, access and limits.\n\n")
                        else { history.put(JSONObject().put("role", "user").put("content", text)); history.put(JSONObject().put("role", "assistant").put("content", response)); while (history.length() > 20) history.remove(0); runCatching { save(a, history.toString(), "chat_history") }; transcript.append("AI ($used): $response\n\n") }
                        sendButton.isEnabled = true; scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
                    }
                }
            }
        }
        dialog.show(); dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, (a.resources.displayMetrics.heightPixels * 0.75).toInt())
    }
}
