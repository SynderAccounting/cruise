package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.tenancy.TenantContext
import jakarta.annotation.PreDestroy
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.springframework.stereotype.Component

/**
 * The threads accepted phase starts are prepared on: daemons named `phase-start-N`, as many as the session limit plus one,
 * idle ones let go after a minute. Every start being prepared holds a session slot ([AgentSessionManager.reserveSlot]), so
 * more threads than slots could only wait; the one extra lets a start that just gave its slot back finish while the next
 * one begins. Sized again on every hand-over, so a limit changed in the settings applies to the next start.
 *
 * A start the idle watchdog gave up on ([PhaseStarts.expire]) gave its slot back while its worker may still be blocked —
 * in Jira, a fetch, a repository lock — so the pool grows by one beside each such worker ([stranded]) until it returns:
 * a few of them would otherwise leave no thread for any start after them.
 */
@Component
class PhaseStartPool(
    private val settings: DeliverySettingsResolver,
) : PhaseStartRunner {
    private val threads = AtomicInteger()

    @Volatile private var strandedWorkers = 0

    private val pool =
        ThreadPoolExecutor(1, 1, 1, TimeUnit.MINUTES, LinkedBlockingQueue()) { work ->
            Thread(work, "phase-start-${threads.incrementAndGet()}").apply { isDaemon = true }
        }.apply { allowCoreThreadTimeOut(true) }

    override fun submit(work: Runnable) {
        resize(size())
        pool.execute(TenantContext.wrap(work))
    }

    override fun stranded(count: Int) {
        strandedWorkers = count.coerceAtLeast(0)
        resize(size())
    }

    override val shuttingDown: Boolean get() = pool.isShutdown

    /** The session limit, plus the one extra, plus a thread beside each stranded worker. */
    private fun size(): Int = settings.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2).coerceAtLeast(1) + 1 + strandedWorkers

    /** The queue is unbounded, so the core size is the pool's size; growing raises the maximum first, shrinking the core. */
    private fun resize(size: Int) =
        synchronized(pool) {
            if (size > pool.maximumPoolSize) {
                pool.maximumPoolSize = size
                pool.corePoolSize = size
            } else if (size < pool.corePoolSize) {
                pool.corePoolSize = size
                pool.maximumPoolSize = size
            }
        }

    /**
     * Takes no more starts; the ones under way are not interrupted. A start cut short would report a reason nobody can
     * act on — `start failed: InterruptedException` — where the startup reconciler, finding its marker, says what
     * happened: the portal restarted while preparing it. The threads are daemons, so they hold up no exit.
     */
    @PreDestroy
    fun shutDown() {
        pool.shutdown()
    }
}
