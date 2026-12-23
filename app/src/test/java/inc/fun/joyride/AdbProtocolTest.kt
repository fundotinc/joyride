package inc.`fun`.joyride

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AdbProtocolTest {
    @Test fun shizukuStateResolverRequiresInstallRunningPermissionAndConfirmation() {
        assertEquals(
            ShizukuStatus.NOT_INSTALLED,
            ShizukuStateResolver.resolve(false, false, false, false, false),
        )
        assertEquals(
            ShizukuStatus.NOT_RUNNING,
            ShizukuStateResolver.resolve(true, false, false, false, false),
        )
        assertEquals(
            ShizukuStatus.PRE_V11,
            ShizukuStateResolver.resolve(true, true, true, false, false),
        )
        assertEquals(
            ShizukuStatus.NEEDS_PERMISSION,
            ShizukuStateResolver.resolve(true, true, false, false, true),
        )
        assertEquals(
            ShizukuStatus.NEEDS_CONFIRMATION,
            ShizukuStateResolver.resolve(true, true, false, true, false),
        )
        assertEquals(
            ShizukuStatus.READY,
            ShizukuStateResolver.resolve(true, true, false, true, true),
        )
        // Live binder (e.g. Shizuku fork, Sui, or package-visibility quirk) must never report NOT_INSTALLED.
        assertEquals(
            ShizukuStatus.READY,
            ShizukuStateResolver.resolve(false, true, false, true, true),
        )
        assertEquals(
            ShizukuStatus.NEEDS_PERMISSION,
            ShizukuStateResolver.resolve(false, true, false, false, true),
        )
    }

    @Test fun buildsScaledDirectInputArgvWithoutShell() {
        assertArrayEquals(
            arrayOf("tap", "540", "1200"),
            AdbCommandBuilder.argvFromDispatch(
                "click",
                JSONObject().put("x", 270).put("y", 600).put("mouse_button", "left"),
                540, 1200, 1080, 2400,
            ),
        )
        assertArrayEquals(
            arrayOf("swipe", "540", "1200", "540", "1200", "600"),
            AdbCommandBuilder.argvFromDispatch(
                "click",
                JSONObject().put("x", 270).put("y", 600).put("mouse_button", "right"),
                540, 1200, 1080, 2400,
            ),
        )
        assertArrayEquals(
            arrayOf("swipe", "100", "1800", "100", "400", "300"),
            AdbCommandBuilder.argvFromDispatch(
                "drag",
                JSONObject().put("from_x", 50).put("from_y", 900).put("to_x", 50).put("to_y", 200).put("duration_ms", 300),
                540, 1200, 1080, 2400,
            ),
        )
        // Out-of-bounds tap must be rejected.
        assertNull(
            AdbCommandBuilder.argvFromDispatch(
                "click",
                JSONObject().put("x", 540).put("y", 10),
                540, 1200, 1080, 2400,
            ),
        )
        assertArrayEquals(
            arrayOf("keyevent", "4"),
            AdbCommandBuilder.argvFromDispatch("press_key", JSONObject().put("key", "back"), 540, 1200, 1080, 2400),
        )
        assertArrayEquals(
            arrayOf("keyevent", "66"),
            AdbCommandBuilder.argvFromDispatch("press_key", JSONObject().put("key", "Enter"), 540, 1200, 1080, 2400),
        )
        assertArrayEquals(
            arrayOf("keyevent", "284"),
            AdbCommandBuilder.argvFromDispatch("press_key", JSONObject().put("key", "spotlight"), 540, 1200, 1080, 2400),
        )
        assertArrayEquals(
            arrayOf("keyevent", "187"),
            AdbCommandBuilder.argvFromDispatch("press_key", JSONObject().put("key", "recents"), 540, 1200, 1080, 2400),
        )
        assertArrayEquals(
            arrayOf("keyevent", "83"),
            AdbCommandBuilder.argvFromDispatch("press_key", JSONObject().put("key", "notifications"), 540, 1200, 1080, 2400),
        )
        assertNull(
            AdbCommandBuilder.argvFromDispatch("press_key", JSONObject().put("key", "unknown_key"), 540, 1200, 1080, 2400),
        )
    }

    @Test fun textArgvAndPrivilegedArgvValidationRejectUnsafeInputs() {
        val encoded = AdbCommandBuilder.textArgv("hello world")
        assertArrayEquals(arrayOf("text", "hello%sworld"), encoded)
        assertTrue(AdbCommandBuilder.isAllowedInputArgv(encoded))

        assertNull(AdbCommandBuilder.textArgv(""))
        assertNull(AdbCommandBuilder.textArgv("line1\nline2"))
        assertNull(AdbCommandBuilder.textArgv("bad\u0000text"))
        assertNull(AdbCommandBuilder.textArgv("emoji ☀️"))

        assertTrue(AdbCommandBuilder.isAllowedInputArgv(arrayOf("tap", "10", "20")))
        assertTrue(AdbCommandBuilder.isAllowedInputArgv(arrayOf("swipe", "1", "2", "3", "4", "250")))
        assertTrue(AdbCommandBuilder.isAllowedInputArgv(arrayOf("keyevent", "0")))
        assertTrue(AdbCommandBuilder.isAllowedInputArgv(arrayOf("keyevent", "4")))

        assertFalse(AdbCommandBuilder.isAllowedInputArgv(null))
        assertFalse(AdbCommandBuilder.isAllowedInputArgv(emptyArray()))
        assertFalse(AdbCommandBuilder.isAllowedInputArgv(arrayOf("shell", "id")))
        assertFalse(AdbCommandBuilder.isAllowedInputArgv(arrayOf("tap", "10;id", "20")))
        assertFalse(AdbCommandBuilder.isAllowedInputArgv(arrayOf("tap", "-1", "20")))
        assertFalse(AdbCommandBuilder.isAllowedInputArgv(arrayOf("swipe", "1", "2", "3", "4", "9999")))
        assertFalse(AdbCommandBuilder.isAllowedInputArgv(arrayOf("keyevent", "999")))
        assertFalse(AdbCommandBuilder.isAllowedInputArgv(arrayOf("text", "has space")))
        assertFalse(AdbCommandBuilder.isAllowedInputArgv(arrayOf("text", "a\nb")))
    }
}
