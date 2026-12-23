package inc.`fun`.joyride.skydive

/**
 * Pure-JVM helpers for structured AccessibilityNodeInfo UI tree perception and
 * automatic background switching between Screenshot mode and UI Node Tree mode.
 */
internal object UiTreeLogic {
    const val MAX_NODES = 60
    const val MAX_CHARS = 3_600
    const val MAX_LABEL_LEN = 64
    const val MAX_OBSERVATION_AGE_MS = 10_000L

    data class UiNode(
        val role: String,
        val label: String,
        val cx: Int,
        val cy: Int,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val clickable: Boolean = false,
        val editable: Boolean = false,
        val scrollable: Boolean = false,
        val checkable: Boolean = false,
        val checked: Boolean = false,
        val focused: Boolean = false,
        val enabled: Boolean = true,
        val sensitive: Boolean = false,
    )

    /** Maps pixel rect bounds onto the normalized 0..999 grid, returning [l, t, r, b, cx, cy] or null. */
    fun normalizeBounds(
        leftPx: Int,
        topPx: Int,
        rightPx: Int,
        bottomPx: Int,
        screenW: Int,
        screenH: Int,
    ): IntArray? {
        if (screenW <= 0 || screenH <= 0) return null
        if (rightPx <= leftPx || bottomPx <= topPx) return null
        if (rightPx <= 0 || bottomPx <= 0 || leftPx >= screenW || topPx >= screenH) return null
        val l = ((leftPx.coerceIn(0, screenW - 1).toLong() * 1000) / screenW).toInt().coerceIn(0, 999)
        val t = ((topPx.coerceIn(0, screenH - 1).toLong() * 1000) / screenH).toInt().coerceIn(0, 999)
        val r = ((rightPx.coerceIn(1, screenW).toLong() * 1000) / screenW).toInt().coerceIn(l, 999)
        val b = ((bottomPx.coerceIn(1, screenH).toLong() * 1000) / screenH).toInt().coerceIn(t, 999)
        val cx = ((l + r) / 2).coerceIn(0, 999)
        val cy = ((t + b) / 2).coerceIn(0, 999)
        return intArrayOf(l, t, r, b, cx, cy)
    }

    /** Short, readable widget role from Android className (e.g. "android.widget.EditText" -> "EditText"). */
    fun shortRole(className: String?): String {
        val raw = className?.substringAfterLast('.')?.trim().orEmpty()
        return raw.ifEmpty { "View" }.take(24)
    }

    /** Sanitize visible text or content description; never emit control characters or secrets. */
    fun sanitizeLabel(raw: String?, sensitive: Boolean): String {
        if (sensitive) return "[REDACTED]"
        if (raw.isNullOrBlank()) return ""
        val single = raw
            .replace(Regex("[\\r\\n\\t]+"), " ")
            .replace('"', '\'')
            .trim()
            .replace(Regex("\\s+"), " ")
        return if (single.length > MAX_LABEL_LEN) single.take(MAX_LABEL_LEN - 1) + "…" else single
    }

    /**
     * Format visible nodes as a compact structured snapshot for Gemini Live.
     * Sensitive/password fields are always redacted.
     */
    fun formatTree(
        appPackage: String,
        nodes: List<UiNode>,
        reason: String,
        maxNodes: Int = MAX_NODES,
        maxChars: Int = MAX_CHARS,
    ): String {
        val out = StringBuilder()
        out.append("UI_TREE app=").append(appPackage)
            .append(" mode=").append(reason)
            .append(" grid=0..999\n")
        var emitted = 0
        for (node in nodes) {
            if (emitted >= maxNodes) break
            val safeLabel = sanitizeLabel(node.label, node.sensitive)
            val line = buildString {
                append(node.role)
                if (safeLabel.isNotEmpty()) append(" \"").append(safeLabel).append('"')
                append(" @(").append(node.cx).append(',').append(node.cy).append(')')
                val flags = mutableListOf<String>()
                if (node.clickable) flags.add("click")
                if (node.editable) flags.add("edit")
                if (node.scrollable) flags.add("scroll")
                if (node.checkable) flags.add(if (node.checked) "on" else "off")
                if (node.focused) flags.add("focus")
                if (!node.enabled) flags.add("disabled")
                if (flags.isNotEmpty()) append(" [").append(flags.joinToString(",")).append(']')
                append('\n')
            }
            if (out.length + line.length > maxChars) break
            out.append(line)
            emitted++
        }
        if (emitted == 0) out.append("(no labeled interactive nodes)\n")
        return out.toString().trimEnd()
    }

    /** Switch automatically to UI Node Tree mode when screenshot capture fails and a tree is available. */
    fun shouldUseTreeOnly(screenshotFailures: Int, treeAvailable: Boolean): Boolean =
        treeAvailable && screenshotFailures >= 1

    /** Allow screen actions when either a screenshot OR a structured UI tree observation is fresh. */
    fun canActWithObservation(
        lastFrameAtMs: Long,
        lastTreeAtMs: Long,
        nowMs: Long,
        maxAgeMs: Long = MAX_OBSERVATION_AGE_MS,
    ): Boolean {
        val frameFresh = lastFrameAtMs > 0L && (nowMs - lastFrameAtMs) <= maxAgeMs
        val treeFresh = lastTreeAtMs > 0L && (nowMs - lastTreeAtMs) <= maxAgeMs
        return frameFresh || treeFresh
    }

    /** Stable content signature used to avoid re-sending identical unchanged UI trees. */
    fun signature(formatted: String): Int = formatted.hashCode()

    /** Finds the smallest node whose normalized bounds contain (x, y) on the 0..999 grid. */
    fun findNodeAt(nodes: List<UiNode>, x: Int, y: Int): UiNode? = nodes
        .filter { x in it.left..it.right && y in it.top..it.bottom }
        .minByOrNull { (it.right - it.left + 1) * (it.bottom - it.top + 1) }
}
