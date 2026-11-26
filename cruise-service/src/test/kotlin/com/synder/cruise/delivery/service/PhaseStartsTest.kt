package com.synder.cruise.delivery.service

import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers
import org.mockito.Mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

private fun anyUuid(): UUID = ArgumentMatchers.any(UUID::class.java) ?: UUID(0, 0)

private fun anySlot(): SlotReservation = ArgumentMatchers.any(SlotReservation::class.java) ?: SlotReservation(UUID(0, 0))

/**
 * The registry of starts being prepared: at most one per task, each holding the session slot it will run in, handed to
 * the pool when the caller's work is done, and given back — slot and place — however its preparation ends.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PhaseStartsTest {
    @Mock lateinit var sessions: AgentSessionManager

    /** The work handed to the pool, not yet run: a test runs it when it wants to. */
    private val submitted = mutableListOf<Runnable>()

    private lateinit var starts: PhaseStarts

    private val taskId: UUID = UUID.randomUUID()

    @BeforeEach
    fun setUp() {
        `when`(sessions.reserveSlot(anyUuid())).thenAnswer { SlotReservation(it.arguments[0] as UUID) }
        starts = PhaseStarts(sessions) { submitted += it }
    }

    @Test
    fun `a start takes the task's place and a session slot`() {
        val start = starts.begin(taskId, "ACME-1")

        assertThat(starts.isPreparing(taskId)).isTrue()
        assertThat(start.taskId).isEqualTo(taskId)
        verify(sessions).reserveSlot(taskId)
    }

    @Test
    fun `a second start of the same task is refused and takes nothing`() {
        starts.begin(taskId, "ACME-1")

        assertThatThrownBy { starts.begin(taskId, "ACME-1") }
            .isInstanceOf(StartAlreadyBeingPrepared::class.java)
            .hasMessage("A start is already being prepared for ACME-1.")
        verify(sessions).reserveSlot(taskId)
    }

    @Test
    fun `a start with no free slot is refused and leaves the task's place free`() {
        `when`(sessions.reserveSlot(taskId)).thenThrow(NoFreeSessionSlot(2))

        assertThatThrownBy { starts.begin(taskId, "ACME-1") }.hasMessage("No free session slot: all 2 session slots of the server are in use.")
        assertThat(starts.isPreparing(taskId)).isFalse()
    }

    @Test
    fun `outside a transaction the start goes to the pool at once`() {
        val start = starts.begin(taskId, "ACME-1")
        var ran = false

        starts.handOff(start) { ran = true }

        assertThat(submitted).hasSize(1)
        submitted.single().run()
        assertThat(ran).isTrue()
    }

    @Test
    fun `however the preparation ends, the slot and the task's place are given back`() {
        val start = starts.begin(taskId, "ACME-1")
        starts.handOff(start) { throw IllegalStateException("git worktree add failed") }

        submitted.single().run()

        verify(sessions).releaseSlot(start.slot)
        assertThat(starts.isPreparing(taskId)).isFalse()
        assertThat(starts.begin(taskId, "ACME-1")).describedAs("the task can be started again").isNotNull()
    }

    /** Not only a pool that is shutting down: whatever the hand-over throws, the start is given up, and whoever handed it over hears why. */
    @Test
    fun `a hand-over the pool refuses gives back the slot and the place, and is reported to its caller`() {
        val refused = mutableListOf<Exception>()
        starts = PhaseStarts(sessions) { throw IllegalArgumentException("core pool size must not exceed the maximum") }
        val start = starts.begin(taskId, "ACME-1")

        starts.handOff(start, onRefused = { refused += it }) {}

        verify(sessions).releaseSlot(start.slot)
        assertThat(starts.isPreparing(taskId)).isFalse()
        assertThat(refused.single()).hasMessage("core pool size must not exceed the maximum")
    }

    @Test
    fun `a start abandoned before it reached the pool gives back what it took`() {
        val start = starts.begin(taskId, "ACME-1")

        starts.abandon(start)

        verify(sessions).releaseSlot(start.slot)
        assertThat(starts.isPreparing(taskId)).isFalse()
        assertThat(submitted).isEmpty()
    }

    @Test
    fun `a cancelled start says so, and why, at the worker's next check`() {
        val start = starts.begin(taskId, "ACME-1")

        assertThat(starts.cancel(taskId, "stopped by kate@acme.example")).isTrue()

        assertThat(start.cancellation).isEqualTo("stopped by kate@acme.example")
        assertThatThrownBy { start.ensureWanted() }
            .isInstanceOf(StartCancelled::class.java)
            .hasMessage("stopped by kate@acme.example")
    }

    @Test
    fun `there is nothing to cancel on a task with no start being prepared`() {
        assertThat(starts.cancel(taskId, "stopped")).isFalse()
        verify(sessions, never()).releaseSlot(anySlot())
    }

    /**
     * The worker's last check and its launch run under the start lock; a cancel waits for them. So a Stop either lands
     * before the check — and nothing launches — or after the launch, when the session it then aborts exists.
     */
    @Test
    fun `a cancel waits for the worker's last check and launch to finish`() {
        val start = starts.begin(taskId, "ACME-1")
        val inside = CountDownLatch(1)
        val leave = CountDownLatch(1)
        val events = java.util.Collections.synchronizedList(mutableListOf<String>())
        val pool = Executors.newFixedThreadPool(2)
        try {
            pool.submit {
                start.underLock {
                    inside.countDown()
                    leave.await(5, TimeUnit.SECONDS)
                    events += "launched"
                }
            }
            assertThat(inside.await(5, TimeUnit.SECONDS)).isTrue()
            val cancelled = pool.submit(Callable { starts.cancel(taskId, "stopped").also { events += "cancelled" } })

            assertThatThrownBy { cancelled.get(200, TimeUnit.MILLISECONDS) }.isInstanceOf(TimeoutException::class.java)
            leave.countDown()
            assertThat(cancelled.get(5, TimeUnit.SECONDS)).isTrue()
            assertThat(events).containsExactly("launched", "cancelled")
        } finally {
            pool.shutdownNow()
        }
    }

    /**
     * A start is over once its session runs: the next start of the task — the next repository, begun when that session
     * ends — must not be refused because the worker has not quite returned yet.
     */
    @Test
    fun `a start whose session has launched no longer holds the task's place`() {
        val launched = starts.begin(taskId, "ACME-1")
        starts.handOff(launched) {}

        launched.markLaunched()

        assertThat(starts.isPreparing(taskId)).isFalse()
        val next = starts.begin(taskId, "ACME-1")
        submitted.single().run()
        assertThat(starts.isPreparing(taskId)).describedAs("the launched start's end leaves the next one in place").isTrue()
        assertThat(starts.cancel(taskId, "stopped")).isTrue()
        assertThat(next.cancellation).isEqualTo("stopped")
        assertThat(launched.cancellation).isNull()
    }

    /** Delete and full rework tear down the worktrees a worker may be preparing: they cancel, then wait for it. */
    @Test
    fun `cancelling and waiting lets a worker that leaves its work in time finish first`() {
        val start = starts.begin(taskId, "ACME-1")
        // The worker's git step: it reaches its next check once the cancel is there, and gives the start up.
        starts.handOff(start) { while (start.cancellation == null) Thread.sleep(5) }
        val worker = Thread { submitted.single().run() }.apply { start() }

        starts.cancelAndWait(taskId, "the task is being deleted")

        worker.join(5_000)
        assertThat(start.cancellation).isEqualTo("the task is being deleted")
        assertThat(starts.isPreparing(taskId)).isFalse()
    }

    @Test
    fun `cancelling and waiting refuses when the start it cancelled is still at its work after the wait`() {
        val start = starts.begin(taskId, "ACME-1")
        starts.handOff(start) {}
        starts.cancelWait = Duration.ofMillis(100)

        assertThatThrownBy { starts.cancelAndWait(taskId, "full rework from IMPLEMENT") }
            .isInstanceOf(StillPreparingAStart::class.java)
            .hasMessage("ACME-1 is still preparing a start; try again in a minute.")
        assertThat(start.cancellation).describedAs("cancelled all the same: it will not launch").isEqualTo("full rework from IMPLEMENT")
    }

    /** A Stop cancelled the start a minute ago; its worker is still in a fetch. The task is not "preparing" any more. */
    @Test
    fun `cancelling and waiting says so when the start still at its work was cancelled before`() {
        val start = starts.begin(taskId, "ACME-1")
        starts.handOff(start) {}
        starts.cancel(taskId, "stopped by kate@acme.example")
        starts.cancelWait = Duration.ofMillis(100)

        assertThatThrownBy { starts.cancelAndWait(taskId, "the task is being deleted") }
            .isInstanceOf(CancelledStartWindingDown::class.java)
            .hasMessage("A cancelled start of ACME-1 is still winding down; try again in a minute.")
        assertThat(start.cancellation).describedAs("the first reason stands").isEqualTo("stopped by kate@acme.example")
    }

    // ── A cancelled start gives the task up ─────────────────────────────────────────────────────────────────────

    /** Stop, then Retry & continue: the stopped start's worker may still be in a fetch, and must not refuse the retry. */
    @Test
    fun `a cancelled start gives the task's place up to the next start, whose slot its worker's end leaves alone`() {
        val stopped = starts.begin(taskId, "ACME-1")
        starts.handOff(stopped) {}
        starts.cancel(taskId, "stopped")

        val next = starts.begin(taskId, "ACME-1")
        submitted.single().run()

        assertThat(starts.isPreparing(taskId)).describedAs("the next start keeps its place when the stopped one's worker returns").isTrue()
        assertThat(starts.holdsPlace(next)).isTrue()
        assertThat(starts.holdsPlace(stopped)).isFalse()
        verify(sessions, never()).releaseSlot(next.slot)
    }

    @Test
    fun `a start still being prepared is not given up by the next start`() {
        starts.begin(taskId, "ACME-1")

        assertThatThrownBy { starts.begin(taskId, "ACME-1") }.isInstanceOf(StartAlreadyBeingPrepared::class.java)
    }

    /** A worker blocked in Jira, a fetch or a repository lock may never return: the task must not wait for it. */
    @Test
    fun `an expired start gives back its place and its slot at once, before its worker returns`() {
        val stuck = starts.begin(taskId, "ACME-1")
        starts.handOff(stuck) {}

        assertThat(starts.expire(stuck, "still preparing after 31 min")).isTrue()

        assertThat(stuck.cancellation).isEqualTo("still preparing after 31 min")
        verify(sessions).releaseSlot(stuck.slot)
        assertThat(starts.isPreparing(taskId)).isFalse()
        assertThat(starts.startOf(taskId)).isNull()
        val next = starts.begin(taskId, "ACME-1")
        submitted.single().run()
        assertThat(starts.holdsPlace(next)).describedAs("the stuck worker's late end leaves the next start alone").isTrue()
    }

    @Test
    fun `a start whose session has launched is not expired`() {
        val start = starts.begin(taskId, "ACME-1")
        start.markLaunched()

        assertThat(starts.expire(start, "still preparing after 31 min")).isFalse()

        assertThat(start.cancellation).isNull()
        verify(sessions, never()).releaseSlot(start.slot)
    }

    /** Its place is given back, but its worker may still be in the git work a teardown would pull from under it. */
    @Test
    fun `a teardown still waits for the worker of a start given up on`() {
        val stuck = starts.begin(taskId, "ACME-1")
        starts.handOff(stuck) {}
        starts.expire(stuck, "still preparing after 31 min")
        starts.cancelWait = Duration.ofMillis(100)

        assertThatThrownBy { starts.cancelAndWait(taskId, "the task is being deleted") }
            .isInstanceOf(CancelledStartWindingDown::class.java)

        submitted.single().run()
        starts.cancelAndWait(taskId, "the task is being deleted")
    }

    @Test
    fun `a teardown waits for the worker of a cancelled start that a later start replaced, as well as for the later one`() {
        val stopped = starts.begin(taskId, "ACME-1")
        starts.handOff(stopped) {}
        starts.cancel(taskId, "stopped")
        val next = starts.begin(taskId, "ACME-1")
        // The later start's worker gives up at its next check, once the teardown has cancelled it.
        starts.handOff(next) { while (next.cancellation == null) Thread.sleep(5) }
        val worker = Thread { submitted[1].run() }.apply { start() }
        starts.cancelWait = Duration.ofMillis(300)

        assertThatThrownBy { starts.cancelAndWait(taskId, "the task is being deleted") }
            .describedAs("the stopped start's worker is still at its work")
            .isInstanceOf(CancelledStartWindingDown::class.java)
        worker.join(5_000)
        assertThat(next.cancellation).isEqualTo("the task is being deleted")
    }

    /** What the task shows is the start the teardown cancelled: while that one is at its work, the task is still preparing. */
    @Test
    fun `a teardown that finds both a start being prepared and an older one winding down says the task is preparing`() {
        val stopped = starts.begin(taskId, "ACME-1")
        starts.handOff(stopped) {}
        starts.cancel(taskId, "stopped")
        starts.handOff(starts.begin(taskId, "ACME-1")) {}
        starts.cancelWait = Duration.ofMillis(100)

        assertThatThrownBy { starts.cancelAndWait(taskId, "the task is being deleted") }.isInstanceOf(StillPreparingAStart::class.java)
    }

    // ── A task being torn down ──────────────────────────────────────────────────────────────────────────────────

    /** A delete or a full rework removes the worktrees a start would prepare: no start may begin while it does. */
    @Test
    fun `a task being torn down refuses every start until the teardown is over`() {
        starts.closing(taskId) {
            assertThatThrownBy { starts.begin(taskId, "ACME-1") }
                .isInstanceOf(TaskBeingTornDown::class.java)
                .hasMessage("A delete or a full rework of ACME-1 is under way; try again once it is done.")
            assertThat(starts.startOf(taskId)).describedAs("the refused start took no place").isNull()
        }

        assertThat(starts.begin(taskId, "ACME-1")).isNotNull()
        verify(sessions).reserveSlot(taskId)
    }

    @Test
    fun `a teardown that throws opens the task again`() {
        assertThatThrownBy { starts.closing(taskId) { throw IllegalStateException("git branch -D failed") } }
            .hasMessage("git branch -D failed")

        assertThat(starts.begin(taskId, "ACME-1")).isNotNull()
    }

    /** A delete is one transaction: until it commits, the task it is deleting is still there for a start to find. */
    @Test
    fun `a teardown inside a transaction keeps the task closed until the transaction completes`() {
        TransactionSynchronizationManager.initSynchronization()
        try {
            starts.closing(taskId) {}
            assertThatThrownBy { starts.begin(taskId, "ACME-1") }.isInstanceOf(TaskBeingTornDown::class.java)

            TransactionSynchronizationManager.getSynchronizations().forEach { it.afterCompletion(TransactionSynchronization.STATUS_COMMITTED) }
        } finally {
            TransactionSynchronizationManager.clearSynchronization()
        }
        assertThat(starts.begin(taskId, "ACME-1")).isNotNull()
    }

    @Test
    fun `two teardowns of the same task keep it closed until the last is over`() {
        starts.closing(taskId) {
            starts.closing(taskId) {}
            assertThatThrownBy { starts.begin(taskId, "ACME-1") }.isInstanceOf(TaskBeingTornDown::class.java)
        }

        assertThat(starts.begin(taskId, "ACME-1")).isNotNull()
    }

    /** The task's marker is compared with it after a trip through the database, which keeps microseconds. */
    @Test
    fun `a start knows when it was accepted, to the microsecond`() {
        starts.clock = { Instant.parse("2026-10-05T08:00:00.123456789Z") }

        val start = starts.begin(taskId, "ACME-1")

        assertThat(start.acceptedAt).isEqualTo(Instant.parse("2026-10-05T08:00:00.123456Z"))
    }

    /** A thread held by a start given up on is not one the next start can have: the pool is told to make room beside it. */
    @Test
    fun `the pool is told how many workers are stranded in starts given up on, until they return`() {
        val stranded = mutableListOf<Int>()
        val runner =
            object : PhaseStartRunner {
                override fun submit(work: Runnable) {
                    submitted += work
                }

                override fun stranded(count: Int) {
                    stranded += count
                }
            }
        starts = PhaseStarts(sessions, runner)
        val first = starts.begin(taskId, "ACME-1")
        starts.handOff(first) {}
        val second = starts.begin(UUID.randomUUID(), "ACME-2")
        starts.handOff(second) {}

        starts.expire(first, "still preparing after 31 min")
        starts.expire(second, "still preparing after 31 min")
        submitted.first().run()

        assertThat(stranded).containsExactly(1, 2, 1)
    }

    @Test
    fun `waiting for a start that is not there returns at once`() {
        assertThat(starts.awaitFinished(taskId, Duration.ofSeconds(30))).isTrue()
    }

    @Test
    fun `waiting for a start gives up after the timeout, and returns as soon as it is over`() {
        val start = starts.begin(taskId, "ACME-1")
        starts.handOff(start) {}

        assertThat(starts.awaitFinished(taskId, Duration.ofMillis(100))).describedAs("still being prepared").isFalse()

        submitted.single().run()
        assertThat(starts.awaitFinished(taskId, Duration.ofSeconds(5))).isTrue()
    }
}
