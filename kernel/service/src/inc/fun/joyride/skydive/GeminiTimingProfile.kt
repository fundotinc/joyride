package inc.`fun`.joyride.skydive

import inc.`fun`.joyride.AccessibilityPerceptionMode
import inc.`fun`.joyride.GeminiPerformanceMode

/**
 * Pure-JVM timing profile for Gemini Live sessions, allowing clean comparison between
 * REGULAR (baseline conservative delays) and SPEED (low-latency real-time tuning).
 */
internal data class GeminiTimingProfile(
    val mode: GeminiPerformanceMode,
    val silenceDurationMs: Int,
    val frameIntervalVisualMs: Long,
    val frameIntervalTreeMs: Long,
    val postActionDelayMs: Long,
    val glideSettleMs: Long,
    val glideTravelMs: Long,
    val adbClickGlideMs: Long,
    val adbDragGlideMs: Long,
    val useHardwareAec: Boolean,
    val echoGateFallbackMs: Long,
    val echoGateAecMs: Long,
    val eventDrivenUiPush: Boolean,
    val eventDebounceMs: Long,
) {
    val isSpeed: Boolean get() = mode == GeminiPerformanceMode.SPEED

    companion object {
        val REGULAR = GeminiTimingProfile(
            mode = GeminiPerformanceMode.REGULAR,
            silenceDurationMs = 700,
            frameIntervalVisualMs = 2_000L,
            frameIntervalTreeMs = 2_000L,
            postActionDelayMs = 800L,
            glideSettleMs = 500L,
            glideTravelMs = 350L,
            adbClickGlideMs = 280L,
            adbDragGlideMs = 240L,
            useHardwareAec = false,
            echoGateFallbackMs = 250L,
            echoGateAecMs = 250L,
            eventDrivenUiPush = false,
            eventDebounceMs = 0L,
        )

        val SPEED = GeminiTimingProfile(
            mode = GeminiPerformanceMode.SPEED,
            silenceDurationMs = 350,
            frameIntervalVisualMs = 1_200L,
            frameIntervalTreeMs = 900L,
            postActionDelayMs = 220L,
            glideSettleMs = 0L, // concurrent cursor animation like OpenAI Skydive
            glideTravelMs = 110L,
            adbClickGlideMs = 110L,
            adbDragGlideMs = 100L,
            useHardwareAec = true,
            echoGateFallbackMs = 150L,
            echoGateAecMs = 60L,
            eventDrivenUiPush = true,
            eventDebounceMs = 180L,
        )

        /** Automatically chooses SPEED or REGULAR based on mode, AEC support, and device RAM. */
        fun resolveAuto(
            perceptionMode: AccessibilityPerceptionMode,
            isAdbMode: Boolean,
            hasHardwareAec: Boolean,
            totalRamMb: Long,
        ): GeminiPerformanceMode = when {
            !isAdbMode && perceptionMode == AccessibilityPerceptionMode.UI_TREE -> GeminiPerformanceMode.SPEED
            totalRamMb in 1L..2_999L -> GeminiPerformanceMode.REGULAR
            isAdbMode && !hasHardwareAec && perceptionMode == AccessibilityPerceptionMode.SCREENSHOT ->
                GeminiPerformanceMode.REGULAR
            hasHardwareAec || totalRamMb >= 3_000L -> GeminiPerformanceMode.SPEED
            else -> GeminiPerformanceMode.REGULAR
        }

        fun forMode(
            mode: GeminiPerformanceMode,
            perceptionMode: AccessibilityPerceptionMode = AccessibilityPerceptionMode.UI_TREE,
            isAdbMode: Boolean = false,
            hasHardwareAec: Boolean = false,
            totalRamMb: Long = 4_096L,
        ): GeminiTimingProfile {
            val resolved = if (mode == GeminiPerformanceMode.AUTO) {
                resolveAuto(perceptionMode, isAdbMode, hasHardwareAec, totalRamMb)
            } else mode
            return when (resolved) {
                GeminiPerformanceMode.REGULAR -> REGULAR
                GeminiPerformanceMode.SPEED, GeminiPerformanceMode.AUTO -> SPEED
            }
        }
    }
}
