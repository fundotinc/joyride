package inc.`fun`.joyride.skydive

import android.os.Bundle
import android.os.Build
import androidx.annotation.RequiresApi
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import org.json.JSONObject

/** Commit one edit to the focused editor. Never use the clipboard or retry an uncertain edit. */
internal object SkydiveEditor {
    // Samsung Clock exposes the unit as part of the accessibility text, but its
    // editable value and selection offsets cover only the leading digits.
    internal fun legacyText(viewId: String?, inputType: Int, value: String): String {
        if (viewId != "com.sec.android.app.clockpackage:id/numberpicker_input" ||
            inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_NUMBER) return value
        return Regex("^([\\p{Nd}]{1,2}), ([^\\p{Nd}\\r\\n,]{1,24})$")
            .matchEntire(value)?.groupValues?.get(1) ?: value
    }

    internal data class LegacyEdit(val value: String, val cursor: Int)
    internal data class LegacyRange(val start: Int, val end: Int)

    internal fun legacyKeyText(chord: String): String? = chord.takeIf { it.matches(Regex("[a-zA-Z0-9]")) }

    internal fun emptyLegacyEditor(value: String, showingHint: Boolean) = value.isEmpty() && showingHint

    internal fun legacyDelete(value: String, start: Int, end: Int, key: String): LegacyEdit? {
        if (start < 0 || end < start || end > value.length) return null
        if (key != "backspace" && key != "delete") return null
        if (listOf(start, end).any { it in 1 until value.length &&
                Character.isHighSurrogate(value[it - 1]) && Character.isLowSurrogate(value[it]) }) return null
        val from = if (start == end && key == "backspace" && start > 0)
            value.offsetByCodePoints(start, -1) else start
        val to = if (start == end && key == "delete" && end < value.length)
            value.offsetByCodePoints(end, 1) else end
        if (from == to) return null
        return LegacyEdit(value.removeRange(from, to), from)
    }

    internal fun legacyCursor(value: String, start: Int, end: Int, key: String): Int? {
        if (start < 0 || end < start || end > value.length) return null
        if (listOf(start, end).any { it in 1 until value.length &&
                Character.isHighSurrogate(value[it - 1]) && Character.isLowSurrogate(value[it]) }) return null
        return when (key) {
            "home" -> 0
            "end" -> value.length
            "left" -> if (start != end || start == 0) start else value.offsetByCodePoints(start, -1)
            "right" -> if (start != end || end == value.length) end else value.offsetByCodePoints(end, 1)
            else -> null
        }
    }

    internal fun legacyShiftRange(value: String, anchor: Int, focus: Int, key: String): LegacyRange? {
        // Android's accessibility action does not retain selection direction.
        if (anchor != focus) return null
        val cursor = legacyCursor(value, focus, focus, key) ?: return null
        return LegacyRange(minOf(anchor, cursor), maxOf(anchor, cursor))
    }

    fun sensitive(type: Int) = when (type and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)) {
        0x81, 0x91, 0xe1, 0x12 -> true // password, visible password, web password, numeric password
        else -> false
    }

    // A Tab may advance the form, but must never activate Send, Go, or Done.
    fun navigation(key: String, options: Int): Int? {
        val action = options and EditorInfo.IME_MASK_ACTION
        return when (key.lowercase()) {
            "tab" -> EditorInfo.IME_ACTION_NEXT.takeIf {
                action == it || options and EditorInfo.IME_FLAG_NAVIGATE_NEXT != 0
            }
            "enter", "return" -> action.takeIf {
                options and EditorInfo.IME_FLAG_NO_ENTER_ACTION == 0 &&
                    (it == EditorInfo.IME_ACTION_NEXT || it == EditorInfo.IME_ACTION_PREVIOUS)
            }
            else -> null
        }
    }

    fun apply(ax: SkydiveWindows, target: SkydiveWindows.Target, params: JSONObject, text: String?): Boolean {
        if (Build.VERSION.SDK_INT < 33) return applyLegacy(ax, target, params, text)
        return applyModern(ax, target, params, text)
    }

    private fun applyLegacy(ax: SkydiveWindows, target: SkydiveWindows.Target, params: JSONObject, text: String?): Boolean {
        if (text != null && (text.isEmpty() || text.length > 8192)) return false
        val node = ax.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        if (!node.refresh() || node.windowId != target.id || !node.isEnabled || !node.isFocused ||
            !node.isEditable || node.isPassword || sensitive(node.inputType)) return false
        val existing = if (node.isShowingHintText) "" else
            legacyText(node.viewIdResourceName, node.inputType, node.text?.toString().orEmpty())
        val start = minOf(node.textSelectionStart, node.textSelectionEnd)
        val end = maxOf(node.textSelectionStart, node.textSelectionEnd)
        if (params.optBoolean("require_selection")) {
            if (params.optBoolean("after_delete")) {
                if (existing.isNotEmpty()) return false
            } else if (existing.isEmpty() || start != 0 || end != existing.length) return false
        }
        if (text == null) {
            val chord = params.optString("key")
            // Match the modern editor's support for a single alphanumeric key.
            // Reuse the text path so the same selection and safety checks apply.
            legacyKeyText(chord)?.let { return applyLegacy(ax, target, params, it) }
            val key = chord.lowercase()
            if (key == "tab") {
                val next = node.focusSearch(View.FOCUS_FORWARD) ?: return false
                if (!next.refresh() || next.windowId != target.id || next.packageName != node.packageName ||
                    !next.isVisibleToUser || !next.isEnabled || next.isFocused || !next.isEditable || next.isPassword ||
                    sensitive(next.inputType)) return false
                return next.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            }
            if (key.startsWith("shift+")) {
                val anchor = node.textSelectionStart
                val focus = node.textSelectionEnd
                val range = legacyShiftRange(existing, anchor, focus, key.removePrefix("shift+")) ?: return false
                if (range.start == anchor && range.end == focus) return true
                return node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, range.start)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, range.end)
                })
            }
            val edit = legacyDelete(existing, start, end, key)
            if (edit != null) {
                val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, edit.value)
                })
                if (ok) node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, edit.cursor)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, edit.cursor)
                })
                return ok
            }
            val cursor = legacyCursor(existing, start, end, key)
            if (cursor != null) {
                if (start == cursor && end == cursor) return true
                return node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursor)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursor)
                })
            }
            if (key != "ctrl+a" || existing.isEmpty()) return false
            if (start == 0 && end == existing.length) return true
            return node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, existing.length)
            })
        }
        if (emptyLegacyEditor(existing, node.isShowingHintText)) {
            return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            })
        }
        // A null value without an explicit hint can mean the app withheld text.
        if (node.text == null || start < 0 || end > existing.length) return false
        val updated = existing.replaceRange(start, end, text)
        val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updated)
        })
        if (ok && end < existing.length) node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start + text.length)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, start + text.length)
        })
        return ok
    }

    @RequiresApi(33)
    private fun applyModern(ax: SkydiveWindows, target: SkydiveWindows.Target, params: JSONObject, text: String?): Boolean {
        if (text != null && (text.isEmpty() || text.length > 8192)) return false
        // dispatch() just rechecked the window and binding against the picture.
        // A keyboard-only editor can accept text and explicit field navigation.
        // There is no node to verify a selection or infer the destination of a tap.
        if (target.input != null) {
            if (params.optBoolean("require_selection")) return false
            val ime = ax.inputMethod ?: return false
            val connection = ime.currentInputConnection ?: return false
            if (text != null) connection.commitText(text, 1, null)
            else {
                val info = ime.currentInputEditorInfo ?: return false
                val action = navigation(params.getString("key"), info.imeOptions) ?: return false
                connection.performEditorAction(action)
            }
            return true
        }
        val node = ax.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        if (!node.refresh() || node.windowId != target.id || !node.isEnabled || !node.isFocused ||
            !node.isEditable || node.isPassword || sensitive(node.inputType)) return false
        val ime = ax.inputMethod
        val info = ime?.currentInputEditorInfo
        if (info != null && (info.packageName != node.packageName?.toString() || sensitive(info.inputType))) return false
        val connection = if (info != null && ime.currentInputStarted) ime.currentInputConnection else null
        val existing = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
        val start = minOf(node.textSelectionStart, node.textSelectionEnd)
        val end = maxOf(node.textSelectionStart, node.textSelectionEnd)
        if (params.optBoolean("require_selection")) {
            if (params.optBoolean("after_delete")) {
                if (existing.isNotEmpty()) return false
            } else if (existing.isEmpty() || start != 0 || end != existing.length) return false
        }
        if (text != null) {
            if (connection != null) {
                connection.commitText(text, 1, null)
                return true
            }
            // Editors without an IME can still implement ACTION_SET_TEXT. Never
            // replace unknown or truncated content when selection isn't available.
            if (start < 0 || end > existing.length || (node.text == null && end != 0)) return false
            val result = existing.replaceRange(start, end, text)
            val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, result)
            })
            if (ok && end < existing.length) node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start + text.length)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, start + text.length)
            })
            return ok
        }
        val chord = params.getString("key")
        if (chord == "ctrl+a") {
            if (existing.isEmpty()) return false
            if (connection != null) { connection.performContextMenuAction(android.R.id.selectAll); return true }
            return node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, existing.length)
            })
        }
        if (connection == null || info == null) return false
        if (chord.equals("tab", ignoreCase = true)) {
            val action = navigation(chord, info.imeOptions) ?: return false
            connection.performEditorAction(action)
            return true
        }
        val key = chord.substringAfterLast('+').lowercase()
        val code = when (key) {
            "backspace" -> KeyEvent.KEYCODE_DEL
            "delete" -> KeyEvent.KEYCODE_FORWARD_DEL
            "left" -> KeyEvent.KEYCODE_DPAD_LEFT
            "right" -> KeyEvent.KEYCODE_DPAD_RIGHT
            "up" -> KeyEvent.KEYCODE_DPAD_UP
            "down" -> KeyEvent.KEYCODE_DPAD_DOWN
            "home" -> KeyEvent.KEYCODE_MOVE_HOME
            "end" -> KeyEvent.KEYCODE_MOVE_END
            "enter", "return" -> {
                val action = info.imeOptions and EditorInfo.IME_MASK_ACTION
                if (action in EditorInfo.IME_ACTION_GO..EditorInfo.IME_ACTION_PREVIOUS) {
                    connection.performEditorAction(action)
                    return true
                }
                KeyEvent.KEYCODE_ENTER
            }
            else -> {
                if (!chord.matches(Regex("[a-zA-Z0-9]"))) return false
                connection.commitText(chord, 1, null)
                return true
            }
        }
        val meta = (if ("ctrl+" in chord) KeyEvent.META_CTRL_ON else 0) or
            (if ("shift+" in chord) KeyEvent.META_SHIFT_ON else 0)
        val now = android.os.SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP))
            connection.sendKeyEvent(KeyEvent(now, now, action, code, 0, meta))
        return true
    }
}
