package com.synder.cruise.delivery.process

import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Where every agent CLI process is started: one thread, `agent-process-launcher`, that lives as long as the portal.
 *
 * The session sandbox runs bwrap with `--die-with-parent` ([SessionSandbox.ISOLATION]), so the run dies with the portal.
 * The kernel's parent-death signal it rests on follows the THREAD that started the process, not the JVM: the moment that
 * thread ends, the whole run gets SIGKILL. A phase's session was started on a phase-start thread, which the pool lets go
 * after a minute idle ([com.synder.cruise.delivery.service.PhaseStartPool]) — so every sandboxed session died about a
 * minute after it began, with exit code 137 and nothing in its log; a request thread of the web server idles out the same
 * way. Started here, a run outlives whatever thread asked for it, and still dies with the JVM, as `--die-with-parent`
 * meant. The launcher only starts the process: reading its output and waiting for it stay with the caller.
 */
object AgentProcessLauncher {
    /** The thread's name, for the logs and the tests. */
    const val THREAD_NAME = "agent-process-launcher"

    /** A single thread, never let go: an idle core thread of a single-thread executor never times out. */
    private val launcher: ExecutorService =
        Executors.newSingleThreadExecutor { work -> Thread(work, THREAD_NAME).apply { isDaemon = true } }

    /**
     * Starts [builder]'s process on the launcher thread and hands it back. What [ProcessBuilder.start] would throw is
     * thrown as it is — an IOException for a binary that is not there — so a caller's handling stays as it was.
     */
    fun start(builder: ProcessBuilder): Process = onLauncher { builder.start() }

    /** Runs [work] on the launcher thread and hands back what it returns, or throws what it threw. */
    internal fun <T> onLauncher(work: () -> T): T =
        try {
            launcher.submit<T> { work() }.get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw e
        }
}
