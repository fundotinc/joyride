package inc.`fun`.joyride

import org.junit.Assert.*
import org.junit.Test

class AdbApprovalGateTest {
    @Test fun approvesMatchingTokenOnceAndBlocksReplay() {
        val gate = AdbApprovalGate(timeoutMs = 30_000L)
        val pending = gate.request("dumpsys battery", nowMs = 1_000L) as AdbApprovalGate.RequestResult.Pending
        val req = pending.request

        assertNull(gate.approve(req.id, "wrong-token", nowMs = 2_000L))
        assertNull(gate.approve("wrong-id", req.token, nowMs = 2_000L))
        assertEquals("dumpsys battery", gate.approve(req.id, req.token, nowMs = 2_000L))
        // Replay must fail closed.
        assertNull(gate.approve(req.id, req.token, nowMs = 2_100L))
    }

    @Test fun expiresAndRejectsConcurrentRequests() {
        val gate = AdbApprovalGate(timeoutMs = 5_000L)
        val first = (gate.request("id", nowMs = 100L) as AdbApprovalGate.RequestResult.Pending).request
        val second = gate.request("whoami", nowMs = 200L)
        assertTrue(second is AdbApprovalGate.RequestResult.Rejected)

        assertNull(gate.approve(first.id, first.token, nowMs = 5_100L))
        assertNull(gate.currentPending())
        // After expiry, a new command can be requested.
        assertTrue(gate.request("whoami", nowMs = 5_200L) is AdbApprovalGate.RequestResult.Pending)
    }

    @Test fun denyAndCancelClearPendingRequest() {
        val gate = AdbApprovalGate()
        val first = (gate.request("getprop ro.build.version.release", nowMs = 0L) as AdbApprovalGate.RequestResult.Pending).request
        assertNull(gate.deny(first.id, "bad-token"))
        assertNotNull(gate.deny(first.id, first.token))
        assertNull(gate.currentPending())

        gate.request("id", nowMs = 10L)
        assertNotNull(gate.cancelAll())
        assertNull(gate.currentPending())
    }

    @Test fun validatesSingleLineShellCommandsStrictly() {
        assertEquals("dumpsys battery", AdbCommandBuilder.validateShellCommand("  dumpsys battery  "))
        assertNull(AdbCommandBuilder.validateShellCommand(""))
        assertNull(AdbCommandBuilder.validateShellCommand("   "))
        assertNull(AdbCommandBuilder.validateShellCommand("echo hi\nrm -rf /"))
        assertNull(AdbCommandBuilder.validateShellCommand("echo hi\recho bye"))
        assertNull(AdbCommandBuilder.validateShellCommand("bad\u0000cmd"))
        assertNull(AdbCommandBuilder.validateShellCommand("a".repeat(AdbCommandBuilder.MAX_SHELL_LENGTH + 1)))
    }
}
