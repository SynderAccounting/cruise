package com.synder.cruise.configuration

import org.springframework.core.task.TaskDecorator
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor

/**
 * The pool the work of a lost access runs on, once the change that took it away commits: the WebSocket sessions of a person
 * who lost access closed ([WebSocketSessions.accessLost]), the sessions of an organization that closed stopped
 * (`OrganizationSessionStops`). `@Async(AccessLossWorkPool.NAME)` names it.
 *
 * Apart from the shared [AsyncWorkPool], which refuses work once it is full — and a flood of one organization's Slack
 * events can fill it. A refused access loss is only logged, and the person it was taken from would keep streaming on an
 * open socket. This work is rare and quick, so this pool never refuses any:
 * - [THREADS] threads, named `access-loss-N`, daemons; one idle for [AsyncWorkPool.KEEP_ALIVE_SECONDS] is let go;
 * - with both busy, the work waits its turn in a queue with no bound;
 * - it runs as the tenant of the thread that handed it over, as on the shared pool.
 *
 * When the portal stops, the work under way and waiting is given [AsyncWorkPool.AWAIT_TERMINATION_SECONDS] to finish.
 */
object AccessLossWorkPool {
    /** The pool's bean name, which `@Async` names. */
    const val NAME = "accessLossWorkPool"

    /** The threads that run the work, at most. */
    const val THREADS = 2

    /** The threads' names: `access-loss-1`, `access-loss-2`. */
    const val THREAD_NAME_PREFIX = "access-loss-"

    /** The pool, its tasks wrapped by [decorator]. A bean: Spring starts it, and stops it with the portal. */
    fun create(decorator: TaskDecorator): ThreadPoolTaskExecutor =
        ThreadPoolTaskExecutor().apply {
            corePoolSize = THREADS
            maxPoolSize = THREADS
            queueCapacity = Int.MAX_VALUE
            keepAliveSeconds = AsyncWorkPool.KEEP_ALIVE_SECONDS
            setAllowCoreThreadTimeOut(true)
            setThreadNamePrefix(THREAD_NAME_PREFIX)
            setDaemon(true)
            setTaskDecorator(decorator)
            setWaitForTasksToCompleteOnShutdown(true)
            setAwaitTerminationSeconds(AsyncWorkPool.AWAIT_TERMINATION_SECONDS)
        }
}
