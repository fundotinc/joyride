package inc.`fun`.joyride

import android.content.Context
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Remote UserService hosted by Shizuku under the user-approved ADB/shell privilege.
 * - [execInput]: re-validates argv and invokes `cmd input` (with `/system/bin/input` fallback) directly without a shell.
 * - [execShell]: runs a single-line command ONLY after the foreground service obtains explicit one-time user approval.
 */
class ShizukuAdbService : IShizukuAdbService.Stub {
    constructor() : super()

    @Suppress("UNUSED_PARAMETER")
    constructor(context: Context) : super()

    private fun runDirect(binary: String, subArgs: Array<String>, prefix: String? = null): String {
        val command = ArrayList<String>(subArgs.size + if (prefix != null) 2 else 1)
        command.add(binary)
        if (prefix != null) command.add(prefix)
        command.addAll(subArgs)
        val process = ProcessBuilder(command)
            .redirectErrorStream(true)
            .start()
        val finished = process.waitFor(CMD_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            return "timeout(${CMD_TIMEOUT_SECONDS}s)"
        }
        val output = runCatching {
            process.inputStream.bufferedReader().use { it.readText() }.trim().take(240)
        }.getOrDefault("")
        val exitCode = process.exitValue()
        return if (exitCode == 0) "OK"
        else "exit=$exitCode ${output.ifEmpty { "(no output)" }}"
    }

    override fun execInput(args: Array<String>?): String {
        if (!AdbCommandBuilder.isAllowedInputArgv(args)) return "invalid_args"
        val firstAttempt = try {
            runDirect("/system/bin/cmd", args!!, prefix = "input")
        } catch (e: Exception) {
            "cmd_err=${e.javaClass.simpleName}: ${e.message.orEmpty().take(80)}"
        }
        if (firstAttempt == "OK") return "OK"
        return try {
            val second = runDirect(AdbCommandBuilder.INPUT_BINARY, args!!)
            if (second == "OK") "OK" else "$firstAttempt | $second"
        } catch (e: Exception) {
            "$firstAttempt | input_err=${e.javaClass.simpleName}: ${e.message.orEmpty().take(80)}"
        }
    }

    override fun execShell(command: String?): String {
        val valid = AdbCommandBuilder.validateShellCommand(command) ?: return "REJECTED: invalid shell command"
        return try {
            val process = ProcessBuilder("/system/bin/sh", "-c", valid)
                .redirectErrorStream(true)
                .start()
            val finished = process.waitFor(SHELL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                return "TIMEOUT(${SHELL_TIMEOUT_SECONDS}s)"
            }
            val output = runCatching {
                process.inputStream.bufferedReader().use { it.readText() }.trim().take(MAX_SHELL_OUTPUT)
            }.getOrDefault("")
            val code = process.exitValue()
            if (output.isEmpty()) "EXIT=$code" else "EXIT=$code\n$output"
        } catch (e: Exception) {
            "ERROR: ${e.javaClass.simpleName}: ${e.message.orEmpty().take(120)}"
        }
    }

    override fun destroy() {
        exitProcess(0)
    }

    companion object {
        private const val CMD_TIMEOUT_SECONDS = 5L
        private const val SHELL_TIMEOUT_SECONDS = 10L
        private const val MAX_SHELL_OUTPUT = 1024
    }
}
