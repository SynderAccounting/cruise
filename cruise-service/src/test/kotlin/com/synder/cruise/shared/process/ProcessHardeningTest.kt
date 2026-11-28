package com.synder.cruise.shared.process

import com.synder.cruise.shared.process.ProcessHardening.Outcome
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.SpringApplication
import org.springframework.boot.bootstrap.DefaultBootstrapContext
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.StandardEnvironment

/**
 * The decisions around the native call. The call itself is not made here — a test JVM made non-dumpable could break
 * Mockito's self-attach for every test after it — but on the built jar, in a Linux container.
 */
class ProcessHardeningTest {
    private val calls = mutableListOf<Pair<Int, Long>>()

    private fun hardening(
        osName: String = "Linux",
        answer: (option: Int) -> Int = { 0 },
    ) = ProcessHardening(osName) { option, arg ->
        calls += option to arg
        answer(option)
    }

    @Test
    fun `on Linux the process is made non-dumpable, and the kernel is asked whether it took`() {
        assertThat(hardening().apply(switch = null)).isEqualTo(Outcome.APPLIED)
        assertThat(calls).containsExactly(4 to 0L, 3 to 0L) // PR_SET_DUMPABLE 0, then PR_GET_DUMPABLE
    }

    @Test
    fun `the switch turns it off, however it is written`() {
        for (value in listOf("off", "OFF", " false ", "0", "no")) {
            calls.clear()
            assertThat(hardening().apply(value)).describedAs(value).isEqualTo(Outcome.SWITCHED_OFF)
            assertThat(calls).describedAs(value).isEmpty()
        }
    }

    @Test
    fun `any other value keeps it on`() {
        for (value in listOf("on", "true", "", "yes")) {
            assertThat(hardening().apply(value)).describedAs(value).isEqualTo(Outcome.APPLIED)
        }
    }

    @Test
    fun `on a system without proc nothing is called`() {
        assertThat(hardening(osName = "Mac OS X").apply(switch = null)).isEqualTo(Outcome.NOT_LINUX)
        assertThat(calls).isEmpty()
    }

    @Test
    fun `a refused call fails open - the portal starts as before`() {
        assertThat(hardening(answer = { -1 }).apply(switch = null)).isEqualTo(Outcome.FAILED)
    }

    @Test
    fun `a call the kernel did not honour fails open`() {
        assertThat(hardening(answer = { if (it == 3) 1 else 0 }).apply(switch = null)).isEqualTo(Outcome.FAILED)
    }

    @Test
    fun `a call that throws fails open, and throws nothing`() {
        val throwing = ProcessHardening("Linux") { _, _ -> throw UnsatisfiedLinkError("no prctl") }

        assertThat(throwing.apply(switch = null)).isEqualTo(Outcome.FAILED)
    }

    /** The listener runs before the portal exists: a switch Spring cannot read must not stop it from starting. */
    @Test
    fun `a switch that cannot be read leaves the hardening on, and stops nothing`() {
        val environment =
            StandardEnvironment().apply {
                propertySources.addFirst(MapPropertySource("server", mapOf(ProcessHardening.SWITCH to "\${nowhere}")))
            }
        val event = ApplicationEnvironmentPreparedEvent(DefaultBootstrapContext(), SpringApplication(), emptyArray(), environment)

        hardening().onApplicationEvent(event)

        assertThat(calls).containsExactly(4 to 0L, 3 to 0L)
    }
}
