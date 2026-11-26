package com.synder.cruise.delivery.service

import com.synder.cruise.shared.process.ChildProcesses
import com.synder.cruise.shared.process.ProcessTree
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Duration
import java.util.concurrent.TimeUnit

/** How a [runBounded] process ended: its exit code — [TIMED_OUT_EXIT_CODE] when it was stopped — and all it printed. */
internal class BoundedRun(
    val exitCode: Int,
    val output: String,
    val timedOut: Boolean,
)

/** What `timeout(1)` answers for a command it had to stop. */
internal const val TIMED_OUT_EXIT_CODE = 124

/** How long the output of a stopped process is waited for once it and its children are gone. */
private const val KILLED_OUTPUT_WAIT_MS = 5_000L

/**
 * Runs [command] in [workingDir] for at most [timeout], its output and its errors read together. Never throws for how the
 * process ended — only when it cannot be started at all.
 *
 * The output is read on a thread of its own, so a process that never ends cannot hold the caller past the limit: read
 * first and waited for after, the limit is never looked at while anything still holds the pipe. One that reaches the
 * limit is killed together with every process it started — they hold the output pipe too, and would otherwise keep it
 * open long after it is gone. [closeInput] hands the process an empty stdin, for a command that might wait on one.
 */
internal fun runBounded(
    command: List<String>,
    workingDir: File,
    timeout: Duration,
    environment: Map<String, String> = emptyMap(),
    closeInput: Boolean = false,
): BoundedRun {
    val builder = ChildProcesses.builder(command).directory(workingDir).redirectErrorStream(true)
    builder.environment().putAll(environment)
    val process = builder.start()
    if (closeInput) process.outputStream.close()
    val output = ByteArrayOutputStream()
    val reader =
        Thread { runCatching { process.inputStream.use { it.copyTo(output) } } }.apply {
            name = "${File(command.first()).name}-output"
            isDaemon = true
            start()
        }
    if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
        ProcessTree.kill(process)
        reader.join(KILLED_OUTPUT_WAIT_MS)
        return BoundedRun(exitCode = TIMED_OUT_EXIT_CODE, output = output.toString(Charsets.UTF_8), timedOut = true)
    }
    reader.join(timeout.toMillis())
    return BoundedRun(exitCode = process.exitValue(), output = output.toString(Charsets.UTF_8), timedOut = false)
}

/** This duration for a message: "15 min", "30 s", "500 ms". */
internal fun Duration.readable(): String =
    when {
        toSeconds() >= 60 -> "${toMinutes()} min"
        toMillis() >= 1000 -> "${toSeconds()} s"
        else -> "${toMillis()} ms"
    }
