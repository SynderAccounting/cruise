package com.synder.cruise.delivery.service

import com.synder.cruise.shared.process.ChildProcesses
import com.synder.cruise.shared.process.ProcessTree
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * How a [runBounded] process ended: its exit code — [TIMED_OUT_EXIT_CODE] when its time ran out, [STOPPED_EXIT_CODE] when
 * its [ProcessWatch] stopped it, with the watch's reason in [stoppedBy] — and all it printed.
 */
internal class BoundedRun(
    val exitCode: Int,
    val output: String,
    val timedOut: Boolean,
    val stoppedBy: String? = null,
)

/** What `timeout(1)` answers for a command it had to stop. */
internal const val TIMED_OUT_EXIT_CODE = 124

/** What a shell answers for a command killed outright: 128 and the signal, SIGKILL. */
internal const val STOPPED_EXIT_CODE = 137

/**
 * What [runBounded] looks at every [every] while its process runs: [reasonToStop] answers why the process must stop now,
 * or null to let it run on. It runs on the caller's thread, between waits, so it may take as long as it needs; one that
 * throws lets the process run on, still held to its time.
 */
internal class ProcessWatch(
    val every: Duration,
    val reasonToStop: () -> String?,
)

/** How long the output of a stopped process is waited for once it and its children are gone. */
private const val KILLED_OUTPUT_WAIT_MS = 5_000L

/**
 * Runs [command] in [workingDir] for at most [timeout], its output and its errors read together. Never throws for how the
 * process ended — only when it cannot be started at all.
 *
 * The output is read on a thread of its own, so a process that never ends cannot hold the caller past the limit: read
 * first and waited for after, the limit is never looked at while anything still holds the pipe. One that reaches the
 * limit is killed together with every process it started — they hold the output pipe too, and would otherwise keep it
 * open long after it is gone. [closeInput] hands the process an empty stdin, for a command that might wait on one. A
 * [watch] is asked while the process runs, and the first reason it gives stops the process the same way. Whatever ends the
 * wait — an interrupt, a failure — a process that has not exited is killed with its tree before this returns or throws.
 */
internal fun runBounded(
    command: List<String>,
    workingDir: File,
    timeout: Duration,
    environment: Map<String, String> = emptyMap(),
    closeInput: Boolean = false,
    watch: ProcessWatch? = null,
): BoundedRun {
    val builder = ChildProcesses.builder(command).directory(workingDir).redirectErrorStream(true)
    builder.environment().putAll(environment)
    val process = builder.start()
    var exited = false
    try {
        if (closeInput) process.outputStream.close()
        val output = ByteArrayOutputStream()
        val reader =
            Thread { runCatching { process.inputStream.use { it.copyTo(output) } } }.apply {
                name = "${File(command.first()).name}-output"
                isDaemon = true
                start()
            }
        val deadline = System.nanoTime() + timeout.toNanos()
        var stoppedBy: String? = null
        while (stoppedBy == null) {
            val left = deadline - System.nanoTime()
            if (left <= 0) break
            val wait = watch?.every?.toNanos()?.coerceAtMost(left) ?: left
            if (process.waitFor(wait, TimeUnit.NANOSECONDS)) {
                exited = true
                reader.join(timeout.toMillis())
                return BoundedRun(exitCode = process.exitValue(), output = output.toString(Charsets.UTF_8), timedOut = false)
            }
            stoppedBy = watch?.let(::reasonOf)
        }
        ProcessTree.kill(process)
        exited = true
        reader.join(KILLED_OUTPUT_WAIT_MS)
        return BoundedRun(
            exitCode = if (stoppedBy == null) TIMED_OUT_EXIT_CODE else STOPPED_EXIT_CODE,
            output = output.toString(Charsets.UTF_8),
            timedOut = stoppedBy == null,
            stoppedBy = stoppedBy,
        )
    } finally {
        if (!exited) ProcessTree.kill(process)
    }
}

/** Why [watch] says its process must stop now; null to let it run on, as it does when the watch itself fails. */
private fun reasonOf(watch: ProcessWatch): String? =
    try {
        watch.reasonToStop()
    } catch (e: Exception) {
        null
    }

/** This duration for a message: "15 min", "30 s", "500 ms". */
internal fun Duration.readable(): String =
    when {
        toSeconds() >= 60 -> "${toMinutes()} min"
        toMillis() >= 1000 -> "${toSeconds()} s"
        else -> "${toMillis()} ms"
    }
