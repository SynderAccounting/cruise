package com.synder.cruise.delivery.service

import java.io.File
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

/**
 * The wrapper that makes an agent's process tree the kernel's preferred OOM victim instead of the
 * portal. Both halves are load-bearing: the adjustment must actually take (and be inherited), and the
 * argv must survive the shell untouched — a prompt is one argument full of spaces and newlines.
 */
class AgentSessionManagerOomTest {
    private fun runWrapped(command: List<String>): String {
        val process = ProcessBuilder(oomSacrificialCommand(command)).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        process.waitFor()
        return output
    }

    @Test
    fun `passes every argument through as it was, spaces and newlines included`() {
        val prompt = "write a plan\n\nfor ACME-1 \"now\""

        val output = runWrapped(listOf("/bin/sh", "-c", "printf '[%s]' \"\$@\"", "wrapped", prompt, "second arg"))

        assertThat(output).isEqualTo("[$prompt][second arg]")
    }

    @Test
    fun `the session and anything it forks are the ones the kernel kills`() {
        assumeTrue(File("/proc/self/oom_score_adj").exists(), "Linux-only: no /proc here")

        // Read from a CHILD of the wrapped command — a build runs at this depth, not at the top.
        val output = runWrapped(listOf("/bin/sh", "-c", "/bin/sh -c 'cat /proc/self/oom_score_adj'"))

        assertThat(output.trim()).isEqualTo("800")
    }

    @Test
    fun `runs the command whether or not proc is there`() {
        assertThat(runWrapped(listOf("/bin/echo", "ran")).trim()).isEqualTo("ran")
    }
}
