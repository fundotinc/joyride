package inc.`fun`.joyride.skydive

import inc.`fun`.joyride.GeminiPerformanceMode
import org.junit.Assert.*
import org.junit.Test

class GeminiTimingProfileTest {
    @Test fun speedProfileReducesLatencyDelaysComparedToRegular() {
        val regular = GeminiTimingProfile.forMode(GeminiPerformanceMode.REGULAR)
        val speed = GeminiTimingProfile.forMode(GeminiPerformanceMode.SPEED)

        assertFalse(regular.isSpeed)
        assertTrue(speed.isSpeed)
        assertTrue(speed.silenceDurationMs < regular.silenceDurationMs)
        assertTrue(speed.frameIntervalTreeMs < regular.frameIntervalTreeMs)
        assertTrue(speed.postActionDelayMs < regular.postActionDelayMs)
        assertEquals(0L, speed.glideSettleMs)
        assertTrue(speed.adbClickGlideMs < regular.adbClickGlideMs)
        assertTrue(speed.eventDrivenUiPush)
        assertFalse(regular.eventDrivenUiPush)
        assertTrue(speed.useHardwareAec)
    }

    @Test fun regularProfilePreservesBaselineValues() {
        val regular = GeminiTimingProfile.forMode(GeminiPerformanceMode.REGULAR)
        assertEquals(700, regular.silenceDurationMs)
        assertEquals(2_000L, regular.frameIntervalVisualMs)
        assertEquals(800L, regular.postActionDelayMs)
        assertEquals(500L, regular.glideSettleMs)
        assertEquals(280L, regular.adbClickGlideMs)
    }
}
