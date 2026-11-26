package com.synder.cruise.delivery.service

import java.io.File
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** One lock per main clone: work on the same clone takes turns, work on two clones does not wait for each other. */
class RepoLocksTest {
    @TempDir lateinit var base: File

    private val pool = Executors.newFixedThreadPool(2)

    @AfterEach
    fun shutDown() {
        pool.shutdownNow()
    }

    /** Holds [clone]'s lock on a thread of its own until [release] opens; returns once it holds it. */
    private fun holding(
        clone: File,
        release: CountDownLatch,
    ) {
        val holds = CountDownLatch(1)
        pool.submit {
            RepoLocks.withLock(clone) {
                holds.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        }
        assertThat(holds.await(5, TimeUnit.SECONDS)).isTrue()
    }

    @Test
    fun `work on a clone waits while another holds it, by whatever path it is named`() {
        val core = File(base, "core").apply { mkdirs() }
        val release = CountDownLatch(1)
        holding(core, release)

        val waiting = pool.submit(Callable { RepoLocks.withLock(File(base, "./core")) { "fetched" } })

        assertThatThrownBy { waiting.get(300, TimeUnit.MILLISECONDS) }.isInstanceOf(TimeoutException::class.java)
        release.countDown()
        assertThat(waiting.get(5, TimeUnit.SECONDS)).isEqualTo("fetched")
    }

    @Test
    fun `work on another clone does not wait`() {
        val release = CountDownLatch(1)
        holding(File(base, "core").apply { mkdirs() }, release)

        try {
            assertThat(RepoLocks.withLock(File(base, "web").apply { mkdirs() }) { "fetched" }).isEqualTo("fetched")
        } finally {
            release.countDown()
        }
    }

    /** Holds [clone]'s node_modules lock on a thread of its own until [release] opens; returns once it holds it. */
    private fun installingIn(
        clone: File,
        release: CountDownLatch,
    ) {
        val holds = CountDownLatch(1)
        pool.submit {
            RepoLocks.withNodeModulesLock(clone) {
                holds.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        }
        assertThat(holds.await(5, TimeUnit.SECONDS)).isTrue()
    }

    /** An npm install is minutes; the git work of a phase start on the same clone must not wait for it, nor it for that. */
    @Test
    fun `the node_modules of a clone have a lock of their own, apart from its git work`() {
        val core = File(base, "core").apply { mkdirs() }
        val release = CountDownLatch(1)
        installingIn(core, release)

        try {
            assertThat(RepoLocks.withLock(core) { "fetched" }).isEqualTo("fetched")
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `a warm-up waits its limit for an install under way, then goes without`() {
        val core = File(base, "core").apply { mkdirs() }
        val release = CountDownLatch(1)
        installingIn(core, release)
        var warmed = false
        val started = System.nanoTime()

        try {
            assertThat(RepoLocks.tryWithNodeModulesLock(File(base, "./core"), Duration.ofMillis(300)) { warmed = true }).isFalse()
        } finally {
            release.countDown()
        }

        assertThat(Duration.ofNanos(System.nanoTime() - started)).isGreaterThanOrEqualTo(Duration.ofMillis(250))
        assertThat(warmed).isFalse()
    }

    @Test
    fun `a warm-up runs once the install it waited for is over`() {
        val core = File(base, "core").apply { mkdirs() }
        val release = CountDownLatch(1)
        installingIn(core, release)

        val warmUp = pool.submit(Callable { RepoLocks.tryWithNodeModulesLock(core, Duration.ofSeconds(10)) { } })
        assertThatThrownBy { warmUp.get(300, TimeUnit.MILLISECONDS) }.isInstanceOf(TimeoutException::class.java)
        release.countDown()

        assertThat(warmUp.get(5, TimeUnit.SECONDS)).isTrue()
    }
}
