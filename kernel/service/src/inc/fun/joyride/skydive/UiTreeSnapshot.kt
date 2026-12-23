package inc.`fun`.joyride.skydive

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Walks the active window's AccessibilityNodeInfo hierarchy in a bounded BFS pass and
 * emits a compact structured UI tree snapshot with normalized 0..999 coordinates.
 * Password and sensitive inputs are always redacted.
 */
internal object UiTreeSnapshot {
    private const val MAX_DEPTH = 12
    private const val MAX_VISITED = 220

    data class Snapshot(val appPackage: String, val nodes: List<UiTreeLogic.UiNode>, val text: String, val signature: Int)

    fun capture(ax: SkydiveWindows, screen: Rect, reason: String = "sync"): Pair<String, Int>? {
        val snap = captureSnapshot(ax, screen, reason) ?: return null
        return snap.text to snap.signature
    }

    fun captureSnapshot(ax: SkydiveWindows, screen: Rect, reason: String = "sync"): Snapshot? {
        val target = runCatching { ax.target() }.getOrNull() ?: return null
        val root = runCatching {
            ax.windows.firstOrNull { it.id == target.id }?.root ?: ax.rootInActiveWindow
        }.getOrNull() ?: return null
        val screenW = screen.width()
        val screenH = screen.height()
        if (screenW <= 0 || screenH <= 0) return null

        val collected = mutableListOf<UiTreeLogic.UiNode>()
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        val rect = Rect()
        var visited = 0

        try {
            while (queue.isNotEmpty() && visited < MAX_VISITED && collected.size < UiTreeLogic.MAX_NODES * 2) {
                val (node, depth) = queue.removeFirst()
                visited++
                if (!node.isVisibleToUser) continue

                val sensitive = node.isPassword || SkydiveEditor.sensitive(node.inputType)
                val clickable = node.isClickable
                val editable = node.isEditable
                val scrollable = node.isScrollable
                val checkable = node.isCheckable
                val focused = node.isFocused
                val label = when {
                    sensitive -> "[REDACTED]"
                    !node.text.isNullOrBlank() && !node.isShowingHintText -> node.text.toString()
                    !node.contentDescription.isNullOrBlank() -> node.contentDescription.toString()
                    !node.hintText.isNullOrBlank() -> node.hintText.toString()
                    else -> ""
                }

                val interesting = sensitive || clickable || editable || scrollable || checkable || focused || label.isNotBlank()
                if (interesting) {
                    node.getBoundsInScreen(rect)
                    val norm = UiTreeLogic.normalizeBounds(rect.left, rect.top, rect.right, rect.bottom, screenW, screenH)
                    if (norm != null) {
                        // Skip giant empty layout containers that aren't scrollable or interactive.
                        val hugeEmpty = (norm[2] - norm[0]) > 920 && (norm[3] - norm[1]) > 920 &&
                            !scrollable && !editable && label.isBlank()
                        if (!hugeEmpty) {
                            collected.add(
                                UiTreeLogic.UiNode(
                                    role = UiTreeLogic.shortRole(node.className?.toString()),
                                    label = label,
                                    left = norm[0],
                                    top = norm[1],
                                    right = norm[2],
                                    bottom = norm[3],
                                    cx = norm[4],
                                    cy = norm[5],
                                    clickable = clickable,
                                    editable = editable,
                                    scrollable = scrollable,
                                    checkable = checkable,
                                    checked = node.isChecked,
                                    focused = focused,
                                    enabled = node.isEnabled,
                                    sensitive = sensitive,
                                )
                            )
                        }
                    }
                }

                if (depth < MAX_DEPTH) {
                    val count = node.childCount
                    for (i in 0 until count) {
                        val child = node.getChild(i) ?: continue
                        queue.addLast(child to (depth + 1))
                    }
                }
            }
        } catch (_: RuntimeException) {
            if (collected.isEmpty()) return null
        }

        val text = UiTreeLogic.formatTree(target.app, collected, reason)
        return Snapshot(target.app, collected, text, UiTreeLogic.signature(text))
    }
}
