package inc.`fun`.joyride

import org.json.JSONObject

/** Status of the Shizuku-backed "Connect with ADB" backend. */
enum class ShizukuStatus {
    NOT_INSTALLED,
    NOT_RUNNING,
    PRE_V11,
    NEEDS_PERMISSION,
    NEEDS_CONFIRMATION,
    READY,
}

/** Pure-JVM state resolver for unit testing Shizuku authorization gating. */
internal object ShizukuStateResolver {
    /**
     * Check `running` (live Shizuku/Sui binder) before `installed` so Shizuku forks,
     * Sui, or package-visibility quirks never falsely report NOT_INSTALLED when a live
     * binder is already connected.
     */
    fun resolve(
        installed: Boolean,
        running: Boolean,
        preV11: Boolean,
        permissionGranted: Boolean,
        userApproved: Boolean,
    ): ShizukuStatus = when {
        running -> when {
            preV11 -> ShizukuStatus.PRE_V11
            !permissionGranted -> ShizukuStatus.NEEDS_PERMISSION
            !userApproved -> ShizukuStatus.NEEDS_CONFIRMATION
            else -> ShizukuStatus.READY
        }
        !installed -> ShizukuStatus.NOT_INSTALLED
        else -> ShizukuStatus.NOT_RUNNING
    }
}

/**
 * Translates validated Joyride actions into safe direct `/system/bin/input` argv arrays.
 * Passing argv directly to ProcessBuilder avoids invoking `/system/bin/sh` entirely.
 */
internal object AdbCommandBuilder {
    const val INPUT_BINARY = "/system/bin/input"

    const val KEYCODE_HOME = 3
    const val KEYCODE_BACK = 4
    const val KEYCODE_DPAD_UP = 19
    const val KEYCODE_DPAD_DOWN = 20
    const val KEYCODE_DPAD_LEFT = 21
    const val KEYCODE_DPAD_RIGHT = 22
    const val KEYCODE_TAB = 61
    const val KEYCODE_ENTER = 66
    const val KEYCODE_DEL = 67
    const val KEYCODE_NOTIFICATION = 83
    const val KEYCODE_FORWARD_DEL = 112
    const val KEYCODE_MOVE_HOME = 122
    const val KEYCODE_MOVE_END = 123
    const val KEYCODE_APP_SWITCH = 187
    const val KEYCODE_ALL_APPS = 284

    const val LONG_PRESS_DURATION_MS = 600
    const val DEFAULT_SWIPE_DURATION_MS = 200
    const val MAX_TEXT_LENGTH = 8192
    const val MAX_SHELL_LENGTH = 1024

    /**
     * Validate a single-line ADB shell command proposed for explicit user approval.
     * Rejects blanks, oversized strings, NUL, newlines, and control characters so the
     * full command can be displayed accurately in the approval prompt.
     */
    fun validateShellCommand(raw: String?): String? {
        val cmd = raw?.trim().orEmpty()
        if (cmd.isEmpty() || cmd.length > MAX_SHELL_LENGTH) return null
        if (cmd.any { it.code < 0x20 || it.code == 0x7F }) return null
        return cmd
    }

    private val nonNegInt = Regex("^\\d{1,5}$")
    private val keyCodePattern = Regex("^\\d{1,3}$")
    private val durationPattern = Regex("^\\d{1,4}$")

    private val keyCodes = mapOf(
        "home" to KEYCODE_HOME,
        "recents" to KEYCODE_APP_SWITCH,
        "notifications" to KEYCODE_NOTIFICATION,
        "back" to KEYCODE_BACK,
        "esc" to KEYCODE_BACK,
        "escape" to KEYCODE_BACK,
        "browser_back" to KEYCODE_BACK,
        "browserback" to KEYCODE_BACK,
        "alt+left" to KEYCODE_BACK,
        "up" to KEYCODE_DPAD_UP,
        "down" to KEYCODE_DPAD_DOWN,
        "left" to KEYCODE_DPAD_LEFT,
        "right" to KEYCODE_DPAD_RIGHT,
        "tab" to KEYCODE_TAB,
        "enter" to KEYCODE_ENTER,
        "return" to KEYCODE_ENTER,
        "backspace" to KEYCODE_DEL,
        "del" to KEYCODE_DEL,
        "delete" to KEYCODE_FORWARD_DEL,
        "forward_delete" to KEYCODE_FORWARD_DEL,
        "home_key" to KEYCODE_MOVE_HOME,
        "end" to KEYCODE_MOVE_END,
        "spotlight" to KEYCODE_ALL_APPS,
        "all_apps" to KEYCODE_ALL_APPS,
    )

    fun scalePoint(
        x: Int,
        y: Int,
        frameWidth: Int,
        frameHeight: Int,
        screenWidth: Int,
        screenHeight: Int,
    ): Pair<Int, Int>? {
        if (frameWidth <= 0 || frameHeight <= 0 || screenWidth <= 0 || screenHeight <= 0) return null
        if (x !in 0 until frameWidth || y !in 0 until frameHeight) return null
        val sx = ((x.toLong() * screenWidth) / frameWidth).toInt().coerceIn(0, screenWidth - 1)
        val sy = ((y.toLong() * screenHeight) / frameHeight).toInt().coerceIn(0, screenHeight - 1)
        return sx to sy
    }

    fun tapArgv(x: Int, y: Int): Array<String> = arrayOf("tap", x.toString(), y.toString())

    fun longPressArgv(x: Int, y: Int, durationMs: Int = LONG_PRESS_DURATION_MS): Array<String> {
        val safe = durationMs.coerceIn(250, 5000)
        return arrayOf("swipe", x.toString(), y.toString(), x.toString(), y.toString(), safe.toString())
    }

    fun swipeArgv(
        fromX: Int,
        fromY: Int,
        toX: Int,
        toY: Int,
        durationMs: Int = DEFAULT_SWIPE_DURATION_MS,
    ): Array<String> {
        val safe = durationMs.coerceIn(50, 5000)
        return arrayOf("swipe", fromX.toString(), fromY.toString(), toX.toString(), toY.toString(), safe.toString())
    }

    fun keyEventArgv(keyCode: Int): Array<String> = arrayOf("keyevent", keyCode.toString())

    fun homeArgv(): Array<String> = keyEventArgv(KEYCODE_HOME)

    /** Map an allowlisted key name to its Android KEYCODE, or null if unsupported. */
    fun keyCodeFor(raw: String): Int? {
        val key = raw.trim().lowercase()
        keyCodes[key]?.let { return it }
        if (key.length == 1) {
            val ch = key[0]
            if (ch in 'a'..'z') return 29 + (ch - 'a')
            if (ch in '0'..'9') return 7 + (ch - '0')
        }
        return null
    }

    /** Encode printable ASCII for `/system/bin/input text` (spaces become `%s`). */
    fun textArgv(text: String): Array<String>? {
        if (text.isEmpty() || text.length > MAX_TEXT_LENGTH) return null
        if (text.any { it.code !in 0x20..0x7E }) return null
        return arrayOf("text", text.replace(" ", "%s"))
    }

    /** Re-validate argv inside the privileged Shizuku UserService before executing `input`. */
    fun isAllowedInputArgv(args: Array<String>?): Boolean {
        if (args == null || args.isEmpty()) return false
        return when (args[0]) {
            "tap" -> args.size == 3 && nonNegInt.matches(args[1]) && nonNegInt.matches(args[2])
            "swipe" -> args.size == 6 &&
                nonNegInt.matches(args[1]) && nonNegInt.matches(args[2]) &&
                nonNegInt.matches(args[3]) && nonNegInt.matches(args[4]) &&
                durationPattern.matches(args[5]) &&
                (args[5].toIntOrNull() ?: 0) in 1..5000
            "keyevent" -> args.size == 2 && keyCodePattern.matches(args[1]) &&
                (args[1].toIntOrNull() ?: -1) in 0..350
            "text" -> args.size == 2 && args[1].isNotEmpty() &&
                args[1].length <= MAX_TEXT_LENGTH * 2 &&
                args[1].all { it.code in 0x21..0x7E }
            else -> false
        }
    }

    /** Translate a Joyride dispatch call into validated `/system/bin/input` argv, or null. */
    fun argvFromDispatch(
        method: String,
        params: JSONObject,
        frameWidth: Int,
        frameHeight: Int,
        screenWidth: Int,
        screenHeight: Int,
    ): Array<String>? = when (method) {
        "click" -> {
            if (!params.has("x") || !params.has("y")) return null
            val pt = scalePoint(
                params.optInt("x", -1), params.optInt("y", -1),
                frameWidth, frameHeight, screenWidth, screenHeight,
            ) ?: return null
            if (params.optString("mouse_button") == "right") longPressArgv(pt.first, pt.second)
            else tapArgv(pt.first, pt.second)
        }
        "drag" -> {
            if (!params.has("from_x") || !params.has("from_y") || !params.has("to_x") || !params.has("to_y")) return null
            val start = scalePoint(
                params.optInt("from_x", -1), params.optInt("from_y", -1),
                frameWidth, frameHeight, screenWidth, screenHeight,
            ) ?: return null
            val end = scalePoint(
                params.optInt("to_x", -1), params.optInt("to_y", -1),
                frameWidth, frameHeight, screenWidth, screenHeight,
            ) ?: return null
            val duration = params.optInt("duration_ms", DEFAULT_SWIPE_DURATION_MS)
            swipeArgv(start.first, start.second, end.first, end.second, duration)
        }
        "type_text" -> textArgv(params.optString("text", ""))
        "press_key" -> keyCodeFor(params.optString("key", ""))?.let(::keyEventArgv)
        else -> null
    }
}
