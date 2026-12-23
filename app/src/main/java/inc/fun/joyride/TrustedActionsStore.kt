package inc.`fun`.joyride

import android.content.Context
import org.json.JSONArray
import java.util.Locale

/**
 * Pure-JVM key builder for "Always allow" remembered approvals.
 * Sensitive credential typing (passwords, card numbers, keys) is intentionally NEVER
 * eligible for permanent allowlisting so secrets always stay explicitly gated.
 */
internal object TrustedActionsLogic {
    const val MAX_TRUSTED_ENTRIES = 100

    fun normalizeKey(kind: String, rawTarget: String): String {
        val k = kind.trim().lowercase(Locale.ROOT)
        val t = rawTarget.trim().replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)
        return "$k:$t"
    }

    /** Only safe, bounded action signatures may be permanently trusted via "Always allow". */
    fun canTrustPermanently(kind: String, toolName: String, targetNodeSensitive: Boolean, reason: String): Boolean {
        if (targetNodeSensitive) return false
        val r = reason.lowercase(Locale.ROOT)
        if ("password" in r || "card number" in r || "credential" in r || "sensitive field" in r) return false
        if (toolName == "type_text") return false
        return kind == "action" || kind == "shell"
    }

    fun buildKey(toolName: String, appPackage: String, targetLabel: String, commandOrArg: String): String {
        val pkg = appPackage.trim().ifBlank { "any" }
        val lbl = targetLabel.trim()
        val arg = commandOrArg.trim()
        return when (toolName) {
            "run_shell" -> normalizeKey("shell", arg)
            "open_app" -> normalizeKey("open_app", arg)
            "tap", "long_press" -> normalizeKey("tap", "$pkg|${lbl.ifBlank { arg }}")
            "press_key" -> normalizeKey("key", "$pkg|$arg")
            else -> normalizeKey("action", "$toolName|$pkg|$arg")
        }
    }
}

/** Persistent user-controlled store for "Always allow" approvals. */
internal class TrustedActionsStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun isTrusted(key: String): Boolean = loadSet().contains(key)

    @Synchronized
    fun allowAlways(key: String) {
        if (key.isBlank()) return
        val items = loadSet().toMutableList()
        items.remove(key)
        items.add(key)
        while (items.size > TrustedActionsLogic.MAX_TRUSTED_ENTRIES) items.removeAt(0)
        save(items)
    }

    @Synchronized
    fun listAll(): List<String> = loadSet().reversed()

    @Synchronized
    fun count(): Int = loadSet().size

    @Synchronized
    fun clear() {
        prefs.edit().remove(KEY_ITEMS).commit()
    }

    private fun loadSet(): List<String> {
        val raw = prefs.getString(KEY_ITEMS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i).trim()
                    if (v.isNotEmpty()) add(v)
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun save(items: List<String>) {
        val arr = JSONArray()
        items.forEach(arr::put)
        prefs.edit().putString(KEY_ITEMS, arr.toString()).commit()
    }

    companion object {
        private const val PREFS_NAME = "trusted_actions"
        private const val KEY_ITEMS = "trusted_list"
    }
}
