package com.synder.cruise.sources.collector

import com.synder.cruise.sources.SourceSettings
import com.synder.cruise.tenancy.TenantContext
import jakarta.annotation.PreDestroy
import java.time.Duration
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.springframework.stereotype.Component

/**
 * The collector's own threads: daemons named `source-collector-N`, as many as `sources.collector.threads` — read on every
 * hand-over, so a change applies to the next collection — idle ones let go after a minute. Never a session's slot, never
 * the thread a phase starts on: a collection may take minutes (Figma keeps its pace), and nothing waits for it. Beside
 * them one `source-sweep` thread for the hourly clean-up.
 */
@Component
class SourceCollectorPool(
    private val sources: SourceSettings,
) : SourceCollectorRunner {
    private val threads = AtomicInteger()

    private val pool =
        ThreadPoolExecutor(1, 1, 1, TimeUnit.MINUTES, LinkedBlockingQueue()) { work ->
            Thread(work, "source-collector-${threads.incrementAndGet()}").apply { isDaemon = true }
        }.apply { allowCoreThreadTimeOut(true) }

    private val sweeper = Executors.newSingleThreadScheduledExecutor { work -> Thread(work, "source-sweep").apply { isDaemon = true } }

    override fun submit(work: Runnable) {
        resize(runCatching { sources.collector().threads }.getOrDefault(1))
        pool.execute(TenantContext.wrap(work))
    }

    override fun every(
        period: Duration,
        work: Runnable,
    ) {
        sweeper.scheduleWithFixedDelay(work, period.toMillis(), period.toMillis(), TimeUnit.MILLISECONDS)
    }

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
     * Takes no more work; a collection under way is not interrupted. One the restart cuts short is found COLLECTING by the
     * next start and collected again from scratch. The threads are daemons, so they hold up no exit.
     */
    @PreDestroy
    fun shutDown() {
        pool.shutdown()
        sweeper.shutdownNow()
    }
}
