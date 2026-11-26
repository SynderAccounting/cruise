package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import java.io.File
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/**
 * The cap a session's builds run under. What matters here is that it lands in GRADLE_USER_HOME — the
 * only place Gradle reads in preference to a repository's own gradle.properties — that the session is
 * told where that is, and that it is rewritten rather than trusted to still be there.
 */
class AgentBuildEnvironmentTest {
    @TempDir lateinit var base: File

    private val settingsResolver = mock(DeliverySettingsResolver::class.java)

    private fun environment(
        jvmArgs: String = AgentBuildEnvironment.DEFAULT_GRADLE_JVM_ARGS,
        forkMaxHeap: String = AgentBuildEnvironment.DEFAULT_FORK_MAX_HEAP,
        codenarcHeap: String = AgentBuildEnvironment.DEFAULT_CODENARC_HEAP,
    ): AgentBuildEnvironment {
        `when`(settingsResolver.getString(DeliverySettingKeys.AGENT_GRADLE_JVM_ARGS, AgentBuildEnvironment.DEFAULT_GRADLE_JVM_ARGS))
            .thenReturn(jvmArgs)
        `when`(settingsResolver.getString(DeliverySettingKeys.AGENT_GRADLE_FORK_MAX_HEAP, AgentBuildEnvironment.DEFAULT_FORK_MAX_HEAP))
            .thenReturn(forkMaxHeap)
        `when`(settingsResolver.getString(DeliverySettingKeys.AGENT_CODENARC_HEAP, AgentBuildEnvironment.DEFAULT_CODENARC_HEAP))
            .thenReturn(codenarcHeap)
        `when`(settingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(base.absolutePath)
        return AgentBuildEnvironment(settingsResolver)
    }

    private fun gradleProperties() = File(base, "${AgentBuildEnvironment.GRADLE_HOME_DIR}/gradle.properties")

    private fun initScript() = File(base, "${AgentBuildEnvironment.GRADLE_HOME_DIR}/${AgentBuildEnvironment.INIT_SCRIPT}")

    private fun leaveBehind(file: File) {
        file.parentFile.mkdirs()
        file.writeText("left by an earlier setting\n")
    }

    @Test
    fun `writes the configured heap cap and points the session at that gradle home`() {
        val env = mutableMapOf<String, String>()

        environment("-Dfile.encoding=UTF-8 -Xmx1500m").apply(env)

        assertThat(gradleProperties()).content().contains("org.gradle.jvmargs=-Dfile.encoding=UTF-8 -Xmx1500m")
        assertThat(env["GRADLE_USER_HOME"]).isEqualTo(File(base, AgentBuildEnvironment.GRADLE_HOME_DIR).absolutePath)
    }

    @Test
    fun `holds the build to one worker and expires an idle daemon`() {
        environment().apply(mutableMapOf())

        assertThat(gradleProperties()).content().contains("org.gradle.parallel=false", "org.gradle.workers.max=1")
        // Three hours of a daemon sitting on its heap is what the default would cost us.
        assertThat(gradleProperties()).content().contains("org.gradle.daemon.idletimeout=600000")
    }

    @Test
    fun `rewrites a file left behind by an earlier setting`() {
        val stale = gradleProperties()
        stale.parentFile.mkdirs()
        stale.writeText("org.gradle.jvmargs=-Xmx8192m\n")

        environment("-Xmx900m").apply(mutableMapOf())

        assertThat(stale).content().contains("org.gradle.jvmargs=-Xmx900m").doesNotContain("8192m")
    }

    @Test
    fun `holds every JVM a build forks and CodeNarc to the configured heaps`() {
        val env = mutableMapOf<String, String>()

        environment(forkMaxHeap = "5g", codenarcHeap = "1536m").apply(env)

        assertThat(initScript()).content().contains("def forkMaxHeap = '5g'", "def codenarcHeap = '1536m'")
        assertThat(env["GRADLE_USER_HOME"]).isEqualTo(File(base, AgentBuildEnvironment.GRADLE_HOME_DIR).absolutePath)
    }

    /** The value is written into a Groovy script: nothing but a heap size may ever reach it. */
    @Test
    fun `a value that is not a heap size falls back to the default`() {
        environment(forkMaxHeap = "4 GB'; println 'x", codenarcHeap = "4096").apply(mutableMapOf())

        assertThat(initScript())
            .content()
            .contains("def forkMaxHeap = '${AgentBuildEnvironment.DEFAULT_FORK_MAX_HEAP}'")
            .contains("def codenarcHeap = '${AgentBuildEnvironment.DEFAULT_CODENARC_HEAP}'")
            .doesNotContain("println 'x")
    }

    @Test
    fun `off for one limit keeps the other`() {
        environment(forkMaxHeap = AgentBuildEnvironment.OFF).apply(mutableMapOf())

        assertThat(initScript()).content().contains("def forkMaxHeap = null", "def codenarcHeap = '2g'")
    }

    @Test
    fun `off for both limits removes the init script`() {
        leaveBehind(initScript())

        environment(forkMaxHeap = AgentBuildEnvironment.OFF, codenarcHeap = AgentBuildEnvironment.OFF).apply(mutableMapOf())

        assertThat(initScript()).doesNotExist()
    }

    /**
     * HOME is the repos base on the server, so Gradle's default home is this same directory: a file `off` merely
     * stopped rewriting would still be read. `off` has to remove it.
     */
    @Test
    fun `off for the daemon removes its gradle properties and keeps the fork limits`() {
        leaveBehind(gradleProperties())
        val env = mutableMapOf<String, String>()

        environment(jvmArgs = AgentBuildEnvironment.OFF).apply(env)

        assertThat(gradleProperties()).doesNotExist()
        assertThat(initScript()).exists()
        assertThat(env).containsKey("GRADLE_USER_HOME")
    }

    /** The project's Gradle home is the session's whatever the limits: off removes the files, not the home. */
    @Test
    fun `off everywhere hands builds back to the repositories' own settings, in the project's Gradle home`() {
        leaveBehind(gradleProperties())
        leaveBehind(initScript())
        val env = mutableMapOf<String, String>()

        val home = environment(AgentBuildEnvironment.OFF, AgentBuildEnvironment.OFF, AgentBuildEnvironment.OFF).apply(env)

        assertThat(gradleProperties()).doesNotExist()
        assertThat(initScript()).doesNotExist()
        assertThat(env["GRADLE_USER_HOME"]).isEqualTo(File(base, AgentBuildEnvironment.GRADLE_HOME_DIR).absolutePath)
        assertThat(home).isEqualTo(File(base, AgentBuildEnvironment.GRADLE_HOME_DIR))
    }
}
