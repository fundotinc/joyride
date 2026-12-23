package inc.`fun`.joyride.skydive

import android.text.InputType.*
import android.view.inputmethod.EditorInfo.*
import org.junit.Assert.*
import org.junit.Test

class EditorBindingTest {
    private val binding = SkydiveWindows.Binding(7, "example.mail")
    private val email = TYPE_CLASS_TEXT or TYPE_TEXT_VARIATION_EMAIL_ADDRESS or TYPE_TEXT_FLAG_NO_SUGGESTIONS

    @Test fun samsungClockNumericAccessibilityTextContainsAUnit() {
        val clockField = "com.sec.android.app.clockpackage:id/numberpicker_input"
        assertEquals("42", SkydiveEditor.legacyText(clockField, TYPE_CLASS_NUMBER, "42, 초"))
        assertEquals("01", SkydiveEditor.legacyText(clockField, TYPE_CLASS_NUMBER, "01, 분"))
        assertEquals("42", SkydiveEditor.legacyText(clockField, TYPE_CLASS_NUMBER, "42, seconds"))
        assertEquals("٤٢", SkydiveEditor.legacyText(clockField, TYPE_CLASS_NUMBER, "٤٢, ثانية"))
        assertEquals("42, 초", SkydiveEditor.legacyText(clockField, TYPE_CLASS_TEXT, "42, 초"))
        assertEquals("42, 초", SkydiveEditor.legacyText("other:id/numberpicker_input", TYPE_CLASS_NUMBER, "42, 초"))
        assertEquals("42, item 2", SkydiveEditor.legacyText(clockField, TYPE_CLASS_NUMBER, "42, item 2"))
    }

    @Test fun legacyDeletionUsesSelectionAndUnicodeCodePoints() {
        assertEquals(SkydiveEditor.LegacyEdit("ac", 1), SkydiveEditor.legacyDelete("abc", 1, 2, "delete"))
        assertEquals(SkydiveEditor.LegacyEdit("ab", 2), SkydiveEditor.legacyDelete("ab😀", 4, 4, "backspace"))
        assertEquals(SkydiveEditor.LegacyEdit("ab", 1), SkydiveEditor.legacyDelete("a😀b", 1, 1, "delete"))
        assertNull(SkydiveEditor.legacyDelete("a😀b", 2, 2, "delete"))
        assertNull(SkydiveEditor.legacyDelete("abc", 0, 0, "backspace"))
    }

    @Test fun legacyCursorMovesAcrossCodePointsAndCollapsesSelections() {
        assertEquals(1, SkydiveEditor.legacyCursor("a😀b", 3, 3, "left"))
        assertEquals(3, SkydiveEditor.legacyCursor("a😀b", 1, 1, "right"))
        assertEquals(1, SkydiveEditor.legacyCursor("a😀b", 1, 3, "left"))
        assertEquals(3, SkydiveEditor.legacyCursor("a😀b", 1, 3, "right"))
        assertEquals(0, SkydiveEditor.legacyCursor("abc", 1, 2, "home"))
        assertEquals(3, SkydiveEditor.legacyCursor("abc", 1, 2, "end"))
        assertNull(SkydiveEditor.legacyCursor("a😀b", 2, 2, "left"))
    }

    @Test fun legacyEmptyEditorAllowsHintsWithoutOverwritingVisibleText() {
        assertTrue(SkydiveEditor.emptyLegacyEditor("", true))
        assertFalse(SkydiveEditor.emptyLegacyEditor("visible", true))
        assertFalse(SkydiveEditor.emptyLegacyEditor("", false))
    }

    @Test fun legacyShiftSelectionUsesValidRangesAndRejectsAmbiguousDirection() {
        assertEquals(SkydiveEditor.LegacyRange(3, 4), SkydiveEditor.legacyShiftRange("abcd", 4, 4, "left"))
        assertEquals(SkydiveEditor.LegacyRange(0, 3), SkydiveEditor.legacyShiftRange("abcd", 3, 3, "home"))
        assertEquals(SkydiveEditor.LegacyRange(1, 3), SkydiveEditor.legacyShiftRange("a😀b", 3, 3, "left"))
        assertNull(SkydiveEditor.legacyShiftRange("abcd", 1, 3, "left"))
        assertNull(SkydiveEditor.legacyShiftRange("a😀b", 2, 2, "left"))
    }

    @Test fun legacySingleKeyInputPreservesCaseAndRejectsChords() {
        assertEquals("A", SkydiveEditor.legacyKeyText("A"))
        assertEquals("7", SkydiveEditor.legacyKeyText("7"))
        assertNull(SkydiveEditor.legacyKeyText("ctrl+a"))
        assertNull(SkydiveEditor.legacyKeyText("ab"))
    }

    @Test fun onlyTheBoundWindowAndAppCanUseTheConnection() {
        assertTrue(binding.matches(7, "example.mail", email))
        assertFalse(binding.matches(8, "example.mail", email))
        assertFalse(binding.matches(7, "other.app", email))
        assertFalse(binding.matches(7, null, email))
        assertFalse(SkydiveWindows.Binding(7, "").matches(7, "", email))
    }

    @Test fun rejectPasswordsAndNonTextConnections() {
        for (variation in listOf(TYPE_TEXT_VARIATION_PASSWORD, TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            TYPE_TEXT_VARIATION_WEB_PASSWORD)) {
            assertFalse(binding.matches(7, "example.mail", TYPE_CLASS_TEXT or variation or TYPE_TEXT_FLAG_NO_SUGGESTIONS))
        }
        for (type in listOf(TYPE_NULL, TYPE_CLASS_PHONE, TYPE_CLASS_NUMBER or TYPE_NUMBER_VARIATION_PASSWORD)) {
            assertFalse(binding.matches(7, "example.mail", type))
        }
    }

    @Test fun restartingInputRetiresTheOldTargetEvenInTheSameWindow() {
        val target = SkydiveWindows.Target(7, "example.mail", null, null, binding)
        assertEquals(target, target.copy())
        assertNotEquals(target, target.copy(input = SkydiveWindows.Binding(7, "example.mail")))
        assertNotEquals(target, target.copy(input = null))
    }

    @Test fun navigateOnlyWhenTheEditorOffersFieldNavigation() {
        assertEquals(IME_ACTION_NEXT, SkydiveEditor.navigation("Tab", IME_ACTION_NEXT))
        assertEquals(IME_ACTION_NEXT, SkydiveEditor.navigation("tab", IME_FLAG_NAVIGATE_NEXT or IME_ACTION_DONE))
        assertEquals(IME_ACTION_NEXT, SkydiveEditor.navigation("Return", IME_ACTION_NEXT))
        assertEquals(IME_ACTION_PREVIOUS, SkydiveEditor.navigation("Enter", IME_ACTION_PREVIOUS))
        assertNull(SkydiveEditor.navigation("Enter", IME_ACTION_NEXT or IME_FLAG_NO_ENTER_ACTION))
        assertNull(SkydiveEditor.navigation("ctrl+Tab", IME_ACTION_NEXT))
        for (action in listOf(IME_ACTION_SEND, IME_ACTION_GO, IME_ACTION_DONE, IME_ACTION_SEARCH, IME_ACTION_NONE)) {
            assertNull(SkydiveEditor.navigation("Tab", action))
            assertNull(SkydiveEditor.navigation("Enter", action))
        }
    }
}
