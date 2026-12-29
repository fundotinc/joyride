package inc.`fun`.joyride

import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.Assume.assumeFalse

/** Actual app entry points, no NVIDIA account, no network and no real history. */
class NvidiaReservationRuntimeTest {
    @Test fun stoppedWorkerCannotReadCredentialsHistoryOrStartInference() {
        val original = InstrumentationRegistry.getInstrumentation().targetContext
        assumeFalse(NvidiaCore.hasKey(original))
        var preferenceReads = 0
        val sandbox = object : ContextWrapper(original) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
                preferenceReads++
                throw AssertionError("Cancelled worker attempted to read account/history storage.")
            }
        }
        val delayed = NvidiaCore.reserveRequest()
        NvidiaCore.cancel()
        try {
            val chat = NvidiaCore.chat(sandbox, "synthetic private prompt", reservation = delayed)
            val proposal = NvidiaCore.propose(sandbox, "open YouTube", reservation = delayed)
            assertFalse(chat.ok); assertEquals("Request stopped.", chat.text)
            assertFalse(proposal.ok); assertEquals("Request stopped.", proposal.text)
            assertEquals(0, preferenceReads)
        } finally { NvidiaCore.cancel() }
    }

    @Test fun replacedReservationCannotReadCredentialsOrPersistChat() {
        val original = InstrumentationRegistry.getInstrumentation().targetContext
        assumeFalse(NvidiaCore.hasKey(original))
        val sandbox = object : ContextWrapper(original) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
                throw AssertionError("Superseded worker attempted credential/history I/O.")
        }
        val first = NvidiaCore.reserveRequest()
        NvidiaCore.reserveRequest()
        try {
            assertEquals("Request stopped.", NvidiaCore.chat(sandbox, "synthetic", reservation = first).text)
            assertEquals("Request stopped.", NvidiaCore.propose(sandbox, "open YouTube", reservation = first).text)
        } finally { NvidiaCore.cancel() }
    }
}
