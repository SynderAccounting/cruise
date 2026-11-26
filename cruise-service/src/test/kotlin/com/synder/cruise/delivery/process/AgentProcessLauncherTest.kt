package com.synder.cruise.delivery.process

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/**
 * The sandbox's `--die-with-parent` kills a run when the thread that started it ends: every agent CLI is started on the
 * launcher's thread, which outlives whatever thread asked for it.
 */
class AgentProcessLauncherTest {
    @Test
    fun `a process asked for by a thread that ends at once runs to its end`() {
        var process: Process? = null
        val asker = thread(name = "short-lived") { process = AgentProcessLauncher.start(ProcessBuilder("sh", "-c", "sleep 1; exit 0")) }
        asker.join()
        assertThat(asker.isAlive).isFalse()

        assertThat(process!!.waitFor(10, TimeUnit.SECONDS)).isTrue()
        assertThat(process!!.exitValue()).isEqualTo(0)
    }

    @Test
    fun `the work runs on one long-lived launcher thread, whichever short-lived thread asks`() {
        val starters =
            (1..3).map {
                var starter: Thread? = null
                thread(name = "asker-$it") { starter = AgentProcessLauncher.onLauncher { Thread.currentThread() } }.join()
                starter!!
            }

        assertThat(starters.map { it.name }).containsOnly(AgentProcessLauncher.THREAD_NAME)
        assertThat(starters.toSet()).hasSize(1)
        assertThat(starters.first().isAlive).isTrue()
        assertThat(starters.first().isDaemon).isTrue()
    }

    @Test
    fun `a binary that is not there fails the start as it always did, with an IOException`() {
        assertThatThrownBy { AgentProcessLauncher.start(ProcessBuilder("/nonexistent/agent-cli")) }.isInstanceOf(IOException::class.java)
    }
}
