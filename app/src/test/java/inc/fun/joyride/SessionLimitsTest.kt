package inc.`fun`.joyride.skydive

import android.os.PowerManager.*
import org.junit.Assert.*
import org.junit.Test

class SessionLimitsTest {
    @Test fun normalAndLightKeepFullSpeedUntilIdle() {
        assertEquals(2_000L, SessionLimits.IDLE_MS)
        for (level in listOf(THERMAL_STATUS_NONE, THERMAL_STATUS_LIGHT)) {
            assertEquals(SessionLimits(30, 1_500_000, true, false), SessionLimits.forState(false, false, level))
            assertEquals(SessionLimits(10, 1_500_000, false, false), SessionLimits.forState(true, false, level))
        }
    }

    @Test fun onlyBatterySaverLowersBitrateAndItDisablesRocking() {
        for (level in THERMAL_STATUS_NONE..THERMAL_STATUS_SHUTDOWN) {
            val warn = level >= THERMAL_STATUS_CRITICAL
            assertEquals(SessionLimits(15, 800_000, false, warn), SessionLimits.forState(false, true, level))
            assertEquals(SessionLimits(10, 800_000, false, warn), SessionLimits.forState(true, true, level))
            assertEquals(SessionLimits(10, 1_500_000, false, warn), SessionLimits.forState(true, false, level))
        }
    }

    @Test fun thermalCapRelaxesWhenThePhoneCools() {
        val states = listOf(THERMAL_STATUS_MODERATE, THERMAL_STATUS_SEVERE, THERMAL_STATUS_CRITICAL,
            THERMAL_STATUS_EMERGENCY, THERMAL_STATUS_SHUTDOWN, THERMAL_STATUS_SEVERE, THERMAL_STATUS_NONE)
            .map { SessionLimits.forState(false, false, it) }
        assertEquals(listOf(20, 15, 15, 15, 15, 15, 30), states.map { it.fps })
        assertEquals(listOf(false, false, true, true, true, false, false), states.map { it.heatWarning })
        assertTrue(states.all { it.bitrateBps == 1_500_000 })
    }
}
