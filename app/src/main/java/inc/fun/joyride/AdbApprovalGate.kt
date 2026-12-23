package inc.`fun`.joyride

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

/**
 * Single-use, fail-closed approval gate for background ADB shell commands.
 *
 * Every command must receive an explicit user approval carrying the exact
 * one-time (requestId, token) pair before expiring. Tokens are never reused
 * or persisted, and at most one command may await approval at a time.
 */
internal class AdbApprovalGate(
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) {
    data class Request(
        val id: String,
        val token: String,
        val command: String,
        val expiresAtMs: Long,
    )

    sealed class RequestResult {
        data class Pending(val request: Request) : RequestResult()
        data class Rejected(val reason: String) : RequestResult()
    }

    private val random = SecureRandom()
    private var pending: Request? = null

    @Synchronized
    fun request(rawCommand: String, nowMs: Long): RequestResult {
        expireLocked(nowMs)
        if (pending != null) {
            return RequestResult.Rejected("Another ADB command is already awaiting approval.")
        }
        val command = AdbCommandBuilder.validateShellCommand(rawCommand)
            ?: return RequestResult.Rejected("Command rejected: empty, too long, or contains control characters/newlines.")
        val tokenBytes = ByteArray(24).also(random::nextBytes)
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes)
        val req = Request(
            id = UUID.randomUUID().toString(),
            token = token,
            command = command,
            expiresAtMs = nowMs + timeoutMs,
        )
        pending = req
        return RequestResult.Pending(req)
    }

    /**
     * Consume the pending request and return its exact command string only when
     * id and token match and the request has not expired.
     */
    @Synchronized
    fun approve(id: String?, token: String?, nowMs: Long): String? {
        expireLocked(nowMs)
        val current = pending ?: return null
        if (id == null || token == null) return null
        val idMatches = current.id == id
        val tokenMatches = MessageDigest.isEqual(
            current.token.toByteArray(Charsets.UTF_8),
            token.toByteArray(Charsets.UTF_8),
        )
        if (!idMatches || !tokenMatches) return null
        pending = null
        return current.command
    }

    /** Deny the pending request. If id/token are given, both must match. */
    @Synchronized
    fun deny(id: String? = null, token: String? = null): String? {
        val current = pending ?: return null
        if (id != null && current.id != id) return null
        if (token != null && !MessageDigest.isEqual(
                current.token.toByteArray(Charsets.UTF_8),
                token.toByteArray(Charsets.UTF_8),
            )
        ) return null
        pending = null
        return current.id
    }

    @Synchronized
    fun expireIfNeeded(nowMs: Long): Request? {
        val current = pending ?: return null
        return if (nowMs >= current.expiresAtMs) {
            pending = null
            current
        } else null
    }

    @Synchronized
    fun cancelAll(): Request? {
        val current = pending
        pending = null
        return current
    }

    @Synchronized
    fun currentPending(): Request? = pending

    private fun expireLocked(nowMs: Long) {
        val current = pending ?: return
        if (nowMs >= current.expiresAtMs) pending = null
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 30_000L
    }
}
