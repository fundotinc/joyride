package inc.`fun`.joyride.skydive

import org.junit.Assert.*
import org.junit.Test

class UiTreeLogicTest {
    @Test fun normalizesPixelBoundsOntoGrid() {
        val norm = UiTreeLogic.normalizeBounds(100, 200, 500, 600, 1000, 2000)
        assertNotNull(norm)
        assertArrayEquals(intArrayOf(100, 100, 500, 300, 300, 200), norm)
        assertNull(UiTreeLogic.normalizeBounds(0, 0, 0, 100, 1000, 2000))
        assertNull(UiTreeLogic.normalizeBounds(1200, 0, 1400, 100, 1000, 2000))
    }

    @Test fun redactsSensitiveNodeLabelsAndTruncatesLongText() {
        assertEquals("[REDACTED]", UiTreeLogic.sanitizeLabel("hunter2", sensitive = true))
        val long = "x".repeat(120)
        val clean = UiTreeLogic.sanitizeLabel(long, sensitive = false)
        assertEquals(UiTreeLogic.MAX_LABEL_LEN, clean.length)
        assertTrue(clean.endsWith("…"))
        assertEquals("Hello 'World'", UiTreeLogic.sanitizeLabel("Hello\n\"World\"", sensitive = false))
    }

    @Test fun formatsCompactStructuredTreeWithFlags() {
        val nodes = listOf(
            UiTreeLogic.UiNode(
                role = "EditText", label = "Search", cx = 500, cy = 120,
                left = 80, top = 90, right = 920, bottom = 150,
                clickable = true, editable = true, focused = true,
            ),
            UiTreeLogic.UiNode(
                role = "Switch", label = "Wi-Fi", cx = 860, cy = 320,
                left = 800, top = 300, right = 920, bottom = 340,
                clickable = true, checkable = true, checked = true,
            ),
            UiTreeLogic.UiNode(
                role = "EditText", label = "secret123", cx = 500, cy = 500,
                left = 100, top = 480, right = 900, bottom = 520,
                editable = true, sensitive = true,
            ),
        )
        val out = UiTreeLogic.formatTree("com.android.settings", nodes, reason = "tree_only")
        assertTrue(out.contains("UI_TREE app=com.android.settings mode=tree_only grid=0..999"))
        assertTrue(out.contains("""EditText "Search" @(500,120) [click,edit,focus]"""))
        assertTrue(out.contains("""Switch "Wi-Fi" @(860,320) [click,on]"""))
        assertTrue(out.contains("""EditText "[REDACTED]" @(500,500) [edit]"""))
        assertFalse(out.contains("secret123"))
    }

    @Test fun switchesModesAndAllowsActionsOnFreshTreeOrScreenshot() {
        assertTrue(UiTreeLogic.shouldUseTreeOnly(screenshotFailures = 1, treeAvailable = true))
        assertFalse(UiTreeLogic.shouldUseTreeOnly(screenshotFailures = 1, treeAvailable = false))
        assertFalse(UiTreeLogic.shouldUseTreeOnly(screenshotFailures = 0, treeAvailable = true))

        assertTrue(UiTreeLogic.canActWithObservation(lastFrameAtMs = 0L, lastTreeAtMs = 9_500L, nowMs = 10_000L))
        assertTrue(UiTreeLogic.canActWithObservation(lastFrameAtMs = 9_500L, lastTreeAtMs = 0L, nowMs = 10_000L))
        assertFalse(UiTreeLogic.canActWithObservation(lastFrameAtMs = 0L, lastTreeAtMs = 0L, nowMs = 10_000L))
        assertFalse(UiTreeLogic.canActWithObservation(lastFrameAtMs = 1_000L, lastTreeAtMs = 1_000L, nowMs = 20_000L))
    }
}
