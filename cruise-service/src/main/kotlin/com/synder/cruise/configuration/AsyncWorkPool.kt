package com.synder.cruise.configuration

import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.RejectedExecutionHandler
import java.util.concurrent.ThreadPoolExecutor
import mu.KotlinLogging
import org.springframework.core.task.TaskDecorator
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor

private val logger = KotlinLogging.logger {}

/**
 * The pool `@Async` work runs on: a Slack event or a Slack modal's submission handled off Slack's request, a person's
 * approval posted on GitHub. The work of a lost access — the sockets of a person whose access changed closed, a closed
 * organization's sessions stopped — runs on a pool of its own that never refuses any ([AccessLossWorkPool]).
 *
 * Bounded. The plain executor before it started a thread per call, with no limit: a burst — one organization's Slack sending
 * its events in a flood — could start threads until the server ran out of memory, for every organization at once.
 * - Up to [THREADS] threads, named `async-N`, daemons, run the work as it comes; one idle for [KEEP_ALIVE_SECONDS] is let go.
 *   As many core threads as maximum ones, so the pool grows before anything waits: a pool that queued first would leave the
 *   work of other organizations behind a few approvals waiting on one organization's slow GitHub.
 * - With every thread busy, up to [QUEUE_CAPACITY] tasks wait their turn.
 * - Beyond that, work is refused at once: nothing of it runs, the log says so with the pool's state, and the caller of the
 *   `@Async` method gets Spring's `TaskRejectedException`. Neither the caller's thread nor its transaction runs the work
 *   instead: a request thread would then wait on GitHub or Slack before it answers. A refused Slack event answers Slack with
 *   an error, and Slack sends the event again; a refused modal submission shows the person Slack's error; a refused approval
 *   on GitHub is logged by its caller.
 *
 * When the portal stops, the work under way and waiting is given [AWAIT_TERMINATION_SECONDS] to finish.
 */
object AsyncWorkPool {
    /** The most threads that run `@Async` work at once. */
    const val THREADS = 16

    /** The most tasks that wait for a thread. */
    const val QUEUE_CAPACITY = 200

    /** How long a thread with nothing to do is kept. */
    const val KEEP_ALIVE_SECONDS = 60

    /** How long the work under way and waiting may take to finish once the portal stops. */
    const val AWAIT_TERMINATION_SECONDS = 30

    /** The threads' names: `async-1`, `async-2`, … */
    const val THREAD_NAME_PREFIX = "async-"

    /** A started pool whose tasks [decorator] wraps; [threads] and [queueCapacity] are smaller only in a test. */
    fun create(
        decorator: TaskDecorator,
        threads: Int = THREADS,
        queueCapacity: Int = QUEUE_CAPACITY,
    ): ThreadPoolTaskExecutor =
        ThreadPoolTaskExecutor().apply {
            corePoolSize = threads
            maxPoolSize = threads
            this.queueCapacity = queueCapacity
            keepAliveSeconds = KEEP_ALIVE_SECONDS
            setAllowCoreThreadTimeOut(true)
            setThreadNamePrefix(THREAD_NAME_PREFIX)
            setDaemon(true)
            setTaskDecorator(decorator)
            setRejectedExecutionHandler(RefuseAndSay)
            setWaitForTasksToCompleteOnShutdown(true)
            setAwaitTerminationSeconds(AWAIT_TERMINATION_SECONDS)
            initialize()
        }

    /** Refuses work the full pool cannot take, and says so: Spring hands the refusal to the caller as `TaskRejectedException`. */
    private object RefuseAndSay : RejectedExecutionHandler {
        override fun rejectedExecution(
            work: Runnable,
            pool: ThreadPoolExecutor,
        ) {
            val state = "all ${pool.maximumPoolSize} async threads are busy and ${pool.queue.size} task(s) are waiting"
            logger.warn { "Async work refused: $state" }
            throw RejectedExecutionException("async work refused: $state")
        }
    }
}
