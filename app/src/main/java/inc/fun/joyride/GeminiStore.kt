package inc.`fun`.joyride

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties.*
import android.util.Base64
import org.json.JSONObject
import java.security.Key
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

/** Stores a user-supplied Gemini API key encrypted with AndroidKeyStore AES-GCM. */
class GeminiStore(context: Context) {
    private val store = context.getSharedPreferences("gemini", Context.MODE_PRIVATE)
    private val alias = "joyride.gemini"

    val configured: Boolean get() = store.contains(KEY_SESSION)

    private fun key(): Key {
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return keys.getKey(alias, null) ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(alias, PURPOSE_ENCRYPT or PURPOSE_DECRYPT)
                    .setBlockModes(BLOCK_MODE_GCM)
                    .setEncryptionPaddings(ENCRYPTION_PADDING_NONE)
                    .build()
            )
            generateKey()
        }
    }

    internal fun save(apiKey: String, model: String = ""): Boolean {
        val config = GeminiConfig.create(apiKey, "") ?: return false
        val payload = JSONObject()
            .put("api_key", config.apiKey)
            .put("model", "")
            .toString()
            .toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val bytes = cipher.iv + cipher.doFinal(payload)
        return store.edit().putString(KEY_SESSION, Base64.encodeToString(bytes, Base64.NO_WRAP)).commit()
    }

    internal fun load(): GeminiConfig? {
        val encoded = store.getString(KEY_SESSION, null) ?: return null
        return runCatching {
            val data = Base64.decode(encoded, Base64.NO_WRAP)
            if (data.size <= 12) return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data.copyOf(12)))
            val json = JSONObject(String(cipher.doFinal(data, 12, data.size - 12), Charsets.UTF_8))
            // Always auto-select a working Gemini Live model (ignore any legacy REST model saved earlier).
            GeminiConfig.create(json.optString("api_key", ""), "")
        }.getOrNull()
    }

    fun clear() {
        store.edit().clear().apply()
        runCatching {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
        }
    }

    companion object {
        private const val KEY_SESSION = "config"
    }
}
