package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/** Where accepted starts are prepared: a few daemon threads, as many as the session limit plus one. */
class PhaseStartPoolTest {
    private val settings = mock(DeliverySettingsResolver::class.java)

    private val pool = PhaseStartPool(settings)

    @AfterEach
    fun shutDown() = pool.shutDown()

    private fun limit(sessions: Int) {
        `when`(settings.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(sessions)
    }

    @Test
    fun `a start is prepared on a daemon thread of its own`() {
        limit(2)
        val ran = CountDownLatch(1)
        var thread: Thread? = null

        pool.submit {
            thread = Thread.currentThread()
            ran.countDown()
        }

        assertThat(ran.await(5, TimeUnit.SECONDS)).isTrue()
        assertThat(thread!!.name).startsWith("phase-start-")
        assertThat(thread!!.isDaemon).isTrue()
    }

    /** Every start being prepared holds a session slot, so more threads than slots could only wait. */
    @Test
    fun `as many starts are prepared at once as there are session slots, plus one`() {
        limit(2)
        assertRunsAtOnce(starts = 5, expected = 3)
    }

    @Test
    fun `the pool follows a session limit raised meanwhile`() {
        limit(1)
        assertRunsAtOnce(starts = 4, expected = 2)

        limit(3)
        assertRunsAtOnce(starts = 6, expected = 4)
    }

    /**
     * A worker stuck in a start the watchdog gave up on holds its thread and no slot: the pool grows by one beside each,
     * or a few stuck workers would leave no thread for any start after them.
     *
     * The shrink shows from the second round on. ThreadPoolExecutor retires an extra thread when it next asks for work,
     * and one already waiting on the queue can be handed a start in the same instant it is told to retire, so the round
     * right after the stranded workers return may still run a start too many. Measured right away, this failed in CI.
     */
    @Test
    fun `the pool makes room beside the workers stranded in starts given up on, and shrinks back once they return`() {
        limit(1)
        pool.stranded(2)
        assertRunsAtOnce(starts = 6, expected = 4)

        pool.stranded(0)
        runAll(starts = 4)
        assertRunsAtOnce(starts = 4, expected = 2)
    }

    /**
     * A start cut short by the shutdown would report a reason nobody can act on; left alone, its marker stays for the
     * startup reconciler, which says the portal restarted while preparing it.
     */
    @Test
    fun `shutting down interrupts no start under way, and says it is shutting down`() {
        limit(2)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        var interrupted = false
        pool.submit {
            entered.countDown()
            try {
                release.await(10, TimeUnit.SECONDS)
            } catch (e: InterruptedException) {
                interrupted = true
            }
            finished.countDown()
        }
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue()

        pool.shutDown()
        assertThat(pool.shuttingDown).isTrue()
        release.countDown()

        assertThat(finished.await(5, TimeUnit.SECONDS)).isTrue()
        assertThat(interrupted).isFalse()
    }

    /**
     * Submits [starts] pieces of work that block until released, and checks that exactly [expected] of them run at once:
     * all of those get in however slowly their threads come up, and no other gets in beside them. Counting what got in
     * before a quiet gap instead undercounted whenever a thread came up late.
     */
    private fun assertRunsAtOnce(
        starts: Int,
        expected: Int,
    ) {
        val entered = Semaphore(0)
        val release = CountDownLatch(1)
        repeat(starts) {
            pool.submit {
                entered.release()
                release.await(10, TimeUnit.SECONDS)
            }
        }
        assertThat(entered.tryAcquire(expected, 10, TimeUnit.SECONDS)).describedAs("$expected starts run at once").isTrue()
        assertThat(entered.tryAcquire(300, TimeUnit.MILLISECONDS)).describedAs("no more than $expected run at once").isFalse()
        release.countDown()
        // The rest run once the first ones leave; wait for them so the next measurement starts from an idle pool.
        assertThat(entered.tryAcquire(starts - expected, 10, TimeUnit.SECONDS)).isTrue()
    }

    /** Runs [starts] pieces of work to the end, however many at once. */
    private fun runAll(starts: Int) {
        val done = CountDownLatch(starts)
        repeat(starts) { pool.submit { done.countDown() } }
        assertThat(done.await(10, TimeUnit.SECONDS)).isTrue()
    }
}
