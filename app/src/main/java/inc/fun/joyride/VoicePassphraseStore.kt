package inc.`fun`.joyride

import android.content.Context
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Pure-JVM salted PBKDF2-HMAC-SHA256 hasher & verifier for voice approval passphrases.
 * Never persists plaintext passphrases and compares digests in constant time.
 */
internal object VoicePassphraseHasher {
    private const val ITERATIONS = 60_000
    private const val KEY_BITS = 256
    private const val SALT_BYTES = 16
    const val MIN_LENGTH = 4
    const val MAX_LENGTH = 64
    const val MAX_ATTEMPTS = 3

    private val DENY_COMMANDS = setOf(
        "deny", "cancel", "reject", "no", "stop", "abort", "never mind", "nevermind", "dont run", "don't run",
    )

    private val random = SecureRandom()

    fun normalize(raw: String): String {
        val lowered = raw.trim().lowercase(Locale.ROOT)
        val cleaned = buildString(lowered.length) {
            for (ch in lowered) {
                when {
                    ch.isLetterOrDigit() || ch == ' ' -> append(ch)
                    ch == '-' || ch == '_' || ch == '\'' -> append(' ')
                    else -> Unit // drop punctuation from speech-to-text output
                }
            }
        }
        return cleaned.trim().replace(Regex("\\s+"), " ")
    }

    fun isValid(raw: String): Boolean {
        val normalized = normalize(raw)
        return normalized.length in MIN_LENGTH..MAX_LENGTH
    }

    fun isDenyCommand(raw: String): Boolean {
        val normalized = normalize(raw)
        return normalized in DENY_COMMANDS
    }

    fun newSalt(): ByteArray = ByteArray(SALT_BYTES).also(random::nextBytes)

    fun hash(rawPassphrase: String, salt: ByteArray): ByteArray {
        val normalized = normalize(rawPassphrase)
        val spec = PBEKeySpec(normalized.toCharArray(), salt, ITERATIONS, KEY_BITS)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    fun verify(spoken: String, expectedHash: ByteArray, salt: ByteArray): Boolean {
        val normalized = normalize(spoken)
        if (normalized.length !in MIN_LENGTH..MAX_LENGTH) return false
        val actual = hash(normalized, salt)
        return MessageDigest.isEqual(actual, expectedHash)
    }

    fun matchesAny(candidates: Collection<String>, expectedHash: ByteArray, salt: ByteArray): Boolean =
        candidates.any { verify(it, expectedHash, salt) }
}

/** Device-local storage for the salted voice approval passphrase hash. */
internal class VoicePassphraseStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    val configured: Boolean
        get() = loadMaterial() != null

    fun set(rawPassphrase: String): Boolean {
        if (!VoicePassphraseHasher.isValid(rawPassphrase)) return false
        val salt = VoicePassphraseHasher.newSalt()
        val digest = VoicePassphraseHasher.hash(rawPassphrase, salt)
        val enc = Base64.getEncoder()
        return prefs.edit()
            .putString(KEY_SALT, enc.encodeToString(salt))
            .putString(KEY_HASH, enc.encodeToString(digest))
            .commit()
    }

    fun clear() {
        prefs.edit().remove(KEY_SALT).remove(KEY_HASH).commit()
    }

    fun verifyCandidate(candidates: Collection<String>): Boolean {
        val (hash, salt) = loadMaterial() ?: return false
        return VoicePassphraseHasher.matchesAny(candidates, hash, salt)
    }

    private fun loadMaterial(): Pair<ByteArray, ByteArray>? {
        val saltB64 = prefs.getString(KEY_SALT, null) ?: return null
        val hashB64 = prefs.getString(KEY_HASH, null) ?: return null
        return runCatching {
            val dec = Base64.getDecoder()
            val salt = dec.decode(saltB64)
            val hash = dec.decode(hashB64)
            if (salt.size < 8 || hash.size != 32) null else hash to salt
        }.getOrNull()
    }

    companion object {
        private const val PREFS_NAME = "voice_passphrase"
        private const val KEY_SALT = "salt_b64"
        private const val KEY_HASH = "hash_b64"
    }
}
