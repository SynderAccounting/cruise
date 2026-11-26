package com.synder.cruise.delivery.service

import java.io.File
import java.time.Duration
import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * A Gradle daemon is not in its session's process tree — re-parented to the portal's JVM once the client that started it
 * exits — so a stopped session's project has its daemons stopped by `gradle --stop` of each distribution of its managed
 * Gradle home, with that home. Fake distributions stand in for Gradle: each writes what it was run with.
 */
class GradleDaemonsTest {
    @TempDir lateinit var home: File

    @TempDir lateinit var out: File

    /** A distribution as a wrapper unpacks it, whose `bin/gradle` writes its arguments and Gradle home to a file of [out]. */
    private fun distribution(
        version: String,
        then: String = "exit 0",
    ): File {
        val gradle = File(home, "${GradleDaemons.DISTS}/gradle-$version-bin/a1b2c3/gradle-$version/bin/gradle")
        gradle.parentFile.mkdirs()
        gradle.writeText("#!/bin/sh\necho \"\$* \$GRADLE_USER_HOME\" >> '${File(out, version).absolutePath}'\necho 'Stopping Daemon(s)'\n$then\n")
        gradle.setExecutable(true)
        return gradle
    }

    private fun ran(version: String): String? = File(out, version).takeIf { it.isFile }?.readText()?.trim()

    @Test
    fun `every distribution of the home is run with --stop and that home, and nothing else`() {
        distribution("8.10")
        distribution("8.14")
        File(home, "${GradleDaemons.DISTS}/gradle-7.6-bin/x/gradle-7.6/bin/gradle").apply {
            parentFile.mkdirs()
            writeText("not executable")
        }

        GradleDaemons().stop(home, "a test")

        assertThat(ran("8.10")).isEqualTo("--stop ${home.absolutePath}")
        assertThat(ran("8.14")).isEqualTo("--stop ${home.absolutePath}")
        assertThat(out.list()).containsExactlyInAnyOrder("8.10", "8.14")
    }

    @Test
    fun `a home with no distribution, or one that hangs or fails, is no error`() {
        GradleDaemons().stop(File(home, "nothing-here"), "a test")

        distribution("8.10", then = "sleep 30")
        distribution("8.14", then = "exit 1")
        val daemons = GradleDaemons().apply { timeout = Duration.ofMillis(500) }
        val started = System.nanoTime()

        daemons.stop(home, "a test")

        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(10))
        assertThat(ran("8.14")).isEqualTo("--stop ${home.absolutePath}")
    }

    @Test
    fun `a later stop runs only if the project is still idle when its turn comes`() {
        distribution("8.10")
        val daemons = GradleDaemons()

        daemons.stopLater(home, "busy") { false }.get(10, TimeUnit.SECONDS)
        assertThat(ran("8.10")).isNull()

        daemons.stopLater(home, "idle") { true }.get(10, TimeUnit.SECONDS)
        assertThat(ran("8.10")).isEqualTo("--stop ${home.absolutePath}")
    }
}
