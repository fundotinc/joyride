package inc.`fun`.joyride.skydive

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Pure-JVM learning dictionary & background action memory (inspired by Operit's
 * structured memory + prompt-hook architecture).
 *
 * Records only safe, non-sensitive completed UI actions so Gemini Live learns the
 * fastest verified path inside the user's apps.
 */
internal object ActionMemoryLogic {
    const val MAX_ENTRIES = 120
    const val MAX_PROMPT_ITEMS = 18
    const val MAX_PROMPT_CHARS = 1_400

    data class MemoryEntry(
        val key: String,
        val appPackage: String,
        val tool: String,
        val label: String,
        val x: Int,
        val y: Int,
        val count: Int,
        val avgMs: Long,
        val lastUsedMs: Long,
    )

    fun makeKey(appPackage: String, tool: String, label: String): String {
        val cleanPkg = appPackage.trim().lowercase(Locale.ROOT).ifEmpty { "global" }
        val cleanTool = tool.trim().lowercase(Locale.ROOT)
        val cleanLabel = label.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ").take(48)
        return "$cleanPkg|$cleanTool|$cleanLabel"
    }

    /** Strictly refuses recording secrets, passwords, typing text, or sensitive apps. */
    fun canRecord(
        tool: String,
        appPackage: String,
        label: String,
        sensitiveNode: Boolean,
    ): Boolean {
        if (sensitiveNode) return false
        if (tool == "type_text" || tool == "run_shell" || tool == "wait") return false
        if (ActionRiskPolicy.isSensitiveApp(appPackage)) return false
        val cleanLabel = label.trim()
        if (cleanLabel.isEmpty() || cleanLabel.equals("[REDACTED]", ignoreCase = true)) return false
        if (tool == "open_app" && ActionRiskPolicy.isSensitiveApp(cleanLabel)) return false
        return true
    }

    fun upsert(
        existing: List<MemoryEntry>,
        appPackage: String,
        tool: String,
        label: String,
        x: Int,
        y: Int,
        durationMs: Long,
        nowMs: Long,
        maxEntries: Int = MAX_ENTRIES,
    ): List<MemoryEntry> {
        val key = makeKey(appPackage, tool, label)
        val safeLabel = label.trim().replace(Regex("[\\r\\n\\t\"]+"), " ").take(48)
        val clampedDuration = durationMs.coerceIn(0L, 60_000L)
        val mutable = existing.toMutableList()
        val idx = mutable.indexOfFirst { it.key == key }
        if (idx >= 0) {
            val prev = mutable[idx]
            val nextCount = prev.count + 1
            val nextAvg = ((prev.avgMs * prev.count) + clampedDuration) / nextCount
            // Exponentially keep latest coordinates for stable fast-path tapping.
            mutable[idx] = prev.copy(
                x = if (x >= 0) x.coerceIn(0, 999) else prev.x,
                y = if (y >= 0) y.coerceIn(0, 999) else prev.y,
                count = nextCount,
                avgMs = nextAvg,
                lastUsedMs = nowMs,
            )
        } else {
            mutable.add(
                MemoryEntry(
                    key = key,
                    appPackage = appPackage.trim().ifEmpty { "global" },
                    tool = tool.trim().lowercase(Locale.ROOT),
                    label = safeLabel,
                    x = if (x >= 0) x.coerceIn(0, 999) else -1,
                    y = if (y >= 0) y.coerceIn(0, 999) else -1,
                    count = 1,
                    avgMs = clampedDuration,
                    lastUsedMs = nowMs,
                )
            )
        }
        return mutable
            .sortedWith(compareByDescending<MemoryEntry> { it.count }.thenByDescending { it.lastUsedMs })
            .take(maxEntries)
    }

    /** Formats a compact fast-path dictionary injected into Gemini Live's prompt. */
    fun formatDictionaryForPrompt(
        entries: List<MemoryEntry>,
        maxItems: Int = MAX_PROMPT_ITEMS,
        maxChars: Int = MAX_PROMPT_CHARS,
    ): String {
        if (entries.isEmpty()) return ""
        val ranked = entries
            .sortedWith(compareByDescending<MemoryEntry> { it.count }.thenByDescending { it.lastUsedMs })
        val out = StringBuilder("LEARNED_SHORTCUTS (verified fast paths from prior sessions):\n")
        var emitted = 0
        for (e in ranked) {
            if (emitted >= maxItems) break
            val line = buildString {
                append("- ")
                if (e.appPackage != "global") append(e.appPackage.substringAfterLast('.')).append(": ")
                append(e.tool).append(" \"").append(e.label).append('"')
                if (e.x >= 0 && e.y >= 0) append(" @(").append(e.x).append(',').append(e.y).append(')')
                append(" [x").append(e.count).append("]\n")
            }
            if (out.length + line.length > maxChars) break
            out.append(line)
            emitted++
        }
        return if (emitted == 0) "" else out.toString().trimEnd()
    }
}

/** Local persistent action memory & dictionary store for Gemini Live learning. */
internal class ActionMemoryStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun record(
        appPackage: String,
        tool: String,
        label: String,
        x: Int = -1,
        y: Int = -1,
        durationMs: Long = 0L,
        sensitiveNode: Boolean = false,
    ) {
        if (!ActionMemoryLogic.canRecord(tool, appPackage, label, sensitiveNode)) return
        val next = ActionMemoryLogic.upsert(
            existing = load(),
            appPackage = appPackage,
            tool = tool,
            label = label,
            x = x,
            y = y,
            durationMs = durationMs,
            nowMs = System.currentTimeMillis(),
        )
        save(next)
    }

    @Synchronized
    fun promptDictionary(): String = ActionMemoryLogic.formatDictionaryForPrompt(load())

    @Synchronized
    fun listAll(): List<ActionMemoryLogic.MemoryEntry> = load()

    @Synchronized
    fun count(): Int = load().size

    @Synchronized
    fun clear() {
        prefs.edit().remove(KEY_ENTRIES).commit()
    }

    private fun load(): List<ActionMemoryLogic.MemoryEntry> {
        val raw = prefs.getString(KEY_ENTRIES, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val key = o.optString("k")
                    if (key.isEmpty()) continue
                    add(
                        ActionMemoryLogic.MemoryEntry(
                            key = key,
                            appPackage = o.optString("p", "global"),
                            tool = o.optString("t"),
                            label = o.optString("l"),
                            x = o.optInt("x", -1),
                            y = o.optInt("y", -1),
                            count = o.optInt("c", 1),
                            avgMs = o.optLong("m", 0L),
                            lastUsedMs = o.optLong("u", 0L),
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun save(entries: List<ActionMemoryLogic.MemoryEntry>) {
        val arr = JSONArray()
        for (e in entries) {
            arr.put(
                JSONObject()
                    .put("k", e.key)
                    .put("p", e.appPackage)
                    .put("t", e.tool)
                    .put("l", e.label)
                    .put("x", e.x)
                    .put("y", e.y)
                    .put("c", e.count)
                    .put("m", e.avgMs)
                    .put("u", e.lastUsedMs)
            )
        }
        prefs.edit().putString(KEY_ENTRIES, arr.toString()).commit()
    }

    companion object {
        private const val PREFS_NAME = "action_memory"
        private const val KEY_ENTRIES = "entries_json"
    }
}
