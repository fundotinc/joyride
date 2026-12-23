package inc.`fun`.joyride

import inc.`fun`.joyride.skydive.ActionMemoryLogic
import inc.`fun`.joyride.skydive.GeminiTimingProfile
import inc.`fun`.joyride.skydive.LivePromptBuilder
import org.junit.Assert.*
import org.junit.Test

class LearningAndTrustTest {
    @Test fun trustedKeysNormalizeAndRefuseSensitivePermanentAllows() {
        assertEquals(
            "tap:com.whatsapp|send",
            TrustedActionsLogic.buildKey("tap", "com.whatsapp", "  Send  ", ""),
        )
        assertEquals(
            "shell:dumpsys battery",
            TrustedActionsLogic.buildKey("run_shell", "", "", "  dumpsys   battery "),
        )
        assertTrue(TrustedActionsLogic.canTrustPermanently("action", "tap", false, "Sensitive action (\"send\")"))
        assertTrue(TrustedActionsLogic.canTrustPermanently("shell", "run_shell", false, "Background ADB shell command"))
        assertFalse(TrustedActionsLogic.canTrustPermanently("action", "type_text", false, "Typing"))
        assertFalse(TrustedActionsLogic.canTrustPermanently("action", "tap", true, "Sensitive field"))
        assertFalse(TrustedActionsLogic.canTrustPermanently("action", "type_text", false, "Text looks like a card number"))
    }

    @Test fun actionMemoryRefusesSecretsAndBuildsRankedDictionary() {
        assertFalse(ActionMemoryLogic.canRecord("type_text", "com.android.chrome", "hello", false))
        assertFalse(ActionMemoryLogic.canRecord("run_shell", "global", "ls", false))
        assertFalse(ActionMemoryLogic.canRecord("tap", "com.phonepe.app", "Pay", false))
        assertFalse(ActionMemoryLogic.canRecord("tap", "com.android.settings", "Secret", true))
        assertTrue(ActionMemoryLogic.canRecord("tap", "com.android.settings", "Display", false))

        var mem = emptyList<ActionMemoryLogic.MemoryEntry>()
        mem = ActionMemoryLogic.upsert(mem, "com.android.settings", "tap", "Display", 480, 310, 120L, 1_000L)
        mem = ActionMemoryLogic.upsert(mem, "com.android.settings", "tap", "Display", 485, 312, 100L, 2_000L)
        mem = ActionMemoryLogic.upsert(mem, "com.android.chrome", "open_app", "Chrome", -1, -1, 400L, 3_000L)

        assertEquals(2, mem.size)
        assertEquals(2, mem.first().count)
        val dict = ActionMemoryLogic.formatDictionaryForPrompt(mem)
        assertTrue(dict.contains("LEARNED_SHORTCUTS"))
        assertTrue(dict.contains("""settings: tap "Display" @(485,312) [x2]"""))
        assertTrue(dict.contains("""chrome: open_app "Chrome" [x1]"""))
    }

    @Test fun promptBuilderCombinesBaseLanguageCustomAndDictionary() {
        val out = LivePromptBuilder.build(
            baseInstruction = "You are Joy.",
            customPrompt = "  Always reply in one short line.  ",
            learnedDictionary = "LEARNED_SHORTCUTS:\n- tap \"Search\"",
            speechLanguageTag = "hi-IN",
        )
        assertTrue(out.contains("You are Joy."))
        assertTrue(out.contains("VOICE_LANGUAGE_PREFERENCE: Prefer understanding and replying in hi-IN"))
        assertTrue(out.contains("USER_CUSTOM_INSTRUCTIONS:\nAlways reply in one short line."))
        assertTrue(out.contains("LEARNED_SHORTCUTS:"))
    }

    @Test fun autoPerformanceModeResolvesBestProfile() {
        assertEquals(
            GeminiPerformanceMode.SPEED,
            GeminiTimingProfile.resolveAuto(
                perceptionMode = AccessibilityPerceptionMode.UI_TREE,
                isAdbMode = false,
                hasHardwareAec = false,
                totalRamMb = 2_048L,
            ),
        )
        assertEquals(
            GeminiPerformanceMode.REGULAR,
            GeminiTimingProfile.resolveAuto(
                perceptionMode = AccessibilityPerceptionMode.SCREENSHOT,
                isAdbMode = true,
                hasHardwareAec = false,
                totalRamMb = 2_048L,
            ),
        )
        assertEquals(
            GeminiPerformanceMode.SPEED,
            GeminiTimingProfile.resolveAuto(
                perceptionMode = AccessibilityPerceptionMode.AUTO,
                isAdbMode = false,
                hasHardwareAec = true,
                totalRamMb = 6_144L,
            ),
        )
    }
}
