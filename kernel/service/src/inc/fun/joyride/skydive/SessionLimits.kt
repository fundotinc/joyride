package inc.`fun`.joyride.skydive

import android.os.PowerManager

/** The lowest applicable ceiling wins. Only system Battery Saver changes the bitrate. */
internal data class SessionLimits(
    val fps: Int,
    val bitrateBps: Int,
    val animateCursor: Boolean,
    val heatWarning: Boolean,
) {
    companion object {
        const val IDLE_MS = 2_000L
        const val NORMAL_BITRATE = 1_500_000

        fun forState(idle: Boolean, saving: Boolean, thermal: Int): SessionLimits {
            val fps = when {
                idle -> 10
                saving || thermal >= PowerManager.THERMAL_STATUS_SEVERE -> 15
                thermal >= PowerManager.THERMAL_STATUS_MODERATE -> 20
                else -> SkydiveVideo.MAX_FPS
            }
            return SessionLimits(fps, if (saving) 800_000 else NORMAL_BITRATE,
                !idle && !saving, thermal >= PowerManager.THERMAL_STATUS_CRITICAL)
        }
    }
}
