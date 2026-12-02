package com.synder.cruise.delivery.service

import java.io.File
import java.time.Duration
import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * A bounded process stays bounded whatever goes wrong while it runs: a watch that fails lets it run on to its time, and a
 * wait that ends early — an interrupt — takes the process and what it started down with it.
 */
class BoundedProcessTest {
    @TempDir lateinit var tmp: File

    @Test
    fun `a watch that fails lets the process run on to its time limit, not past it`() {
        val started = System.nanoTime()

        val run =
            runBounded(listOf("sleep", "30"), tmp, Duration.ofMillis(600), watch = ProcessWatch(Duration.ofMillis(50)) { error("no size today") })

        assertThat(run.timedOut).isTrue()
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(10))
    }

    @Test
    fun `a wait that ends early kills the process before it is left`() {
        val pidFile = File(tmp, "pid")
        val caller =
            Thread {
                runCatching { runBounded(listOf("sh", "-c", "echo $$ > ${pidFile.absolutePath}; exec sleep 30"), tmp, Duration.ofSeconds(30)) }
            }
        caller.start()
        val pid = waitFor { pidFile.readTextOrNull()?.trim()?.toLongOrNull() }

        caller.interrupt()
        caller.join(TimeUnit.SECONDS.toMillis(10))

        assertThat(
            waitFor {
                ProcessHandle
                    .of(pid)
                    .map { !it.isAlive }
                    .orElse(true)
                    .takeIf { it }
            },
        ).isTrue()
    }

    private fun File.readTextOrNull(): String? = takeIf { it.isFile }?.readText()

    /** What [read] gives once it gives something, within ten seconds. */
    private fun <T : Any> waitFor(read: () -> T?): T {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < until) {
            read()?.let { return it }
            Thread.sleep(20)
        }
        error("nothing came within ten seconds")
    }
}
