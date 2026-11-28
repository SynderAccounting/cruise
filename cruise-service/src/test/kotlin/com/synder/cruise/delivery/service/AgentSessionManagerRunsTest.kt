package com.synder.cruise.delivery.service

import com.synder.cruise.configuration.WebSocketEventPublisher
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.engine.AgentEngine
import com.synder.cruise.delivery.engine.AuthMethod
import com.synder.cruise.delivery.engine.ClaudeProcessEnvironment
import com.synder.cruise.delivery.engine.EngineChoice
import com.synder.cruise.delivery.engine.EngineSelector
import com.synder.cruise.delivery.process.AgentRun
import com.synder.cruise.delivery.process.AgentRuns
import com.synder.cruise.delivery.process.ProjectAgentRuns
import com.synder.cruise.delivery.process.ProjectHome
import com.synder.cruise.delivery.process.SandboxConfinement
import com.synder.cruise.delivery.process.SandboxLayout
import com.synder.cruise.delivery.process.SandboxSelfCheck
import com.synder.cruise.delivery.process.SystemPath
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.io.File
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mock
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

/**
 * A session runs in the run its project opens for it ([AgentRuns]): the project's home and caches, a temporary directory of
 * its own — deleted on every ending, a start that never happened included.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AgentSessionManagerRunsTest {
    @Mock lateinit var taskRepository: DeliveryTaskRepository

    @Mock lateinit var wsPublisher: WebSocketEventPublisher

    @Mock lateinit var credentialResolver: CredentialResolver

    @Mock lateinit var settings: DeliverySettingsResolver

    @Mock lateinit var engineSelector: EngineSelector

    @Mock lateinit var localSessions: LocalSessionPolicy

    @TempDir lateinit var base: File

    private val acme = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme-web")
    private val root get() = File(base, ".projects/acme-web")

    private fun manager(
        runs: AgentRuns,
        gradleDaemons: GradleDaemons = GradleDaemons(),
    ): AgentSessionManager {
        val taskLog = taskLogSpy(taskRepository)
        return AgentSessionManager(
            taskWriter(taskRepository),
            wsPublisher,
            credentialResolver,
            settings,
            engineSelector,
            PhaseTimeline(taskWriter(taskRepository), taskLog),
            AgentBuildEnvironment(settings),
            taskLog,
            localSessions,
            gradleDaemons,
            runs,
        )
    }

    private fun projectRuns() =
        ProjectAgentRuns(
            ProjectHome(settings) { TenantContext.get() },
            settings,
            mock(SandboxSelfCheck::class.java),
            mock(ClaudeProcessEnvironment::class.java),
        )

    /** An engine whose "CLI" is [argv], or one that cannot put its sign-in together when [argv] is null. */
    private fun launchesOn(argv: List<String>?) {
        `when`(settings.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(2)
        `when`(settings.getInt(DeliverySettingKeys.MAX_TURNS_PER_PHASE, 100)).thenReturn(100)
        // Every text setting its default — the repositories' base is the project's directory.
        `when`(settings.getString(anyString(), anyString())).thenAnswer { invocation ->
            if (invocation.getArgument<String>(0) == DeliverySettingKeys.REPOS_BASE_PATH) root.path else invocation.getArgument(1)
        }
        val engine =
            object : AgentEngine {
                override val id = "fake"
                override val displayName = "Fake"
                override val modelsSetting = "delivery.test-models"
                override val supportedAuth = listOf(AuthMethod.SUBSCRIPTION)
                override val apiKeyEnvVar: String? = null

                override fun buildCommand(
                    prompt: String,
                    model: String?,
                    maxTurns: Int,
                ): List<String> = argv ?: listOf("true")

                override fun formatOutputLine(rawLine: String): String = rawLine

                override fun injectAuthEnv(
                    env: MutableMap<String, String>,
                    creds: CredentialResolver,
                    method: AuthMethod,
                ) {
                    if (argv == null) throw IllegalStateException("no sign-in")
                }
            }
        `when`(engineSelector.resolveLive(anyString())).thenReturn(EngineChoice(engine, model = null, authMethod = AuthMethod.SUBSCRIPTION))
    }

    private fun sink(printed: MutableList<String>) =
        object : SessionSink {
            override val key: UUID = UUID.randomUUID()
            override val workingDir: String? = null
            override val wsChannelId: String? = null

            override fun onStart() {}

            override fun onStartFailure() {}

            override fun appendLog(text: String) {
                printed += text
            }

            override fun onFinish(success: Boolean) {}
        }

    @Test
    fun `a project's session runs with the project's home, Gradle home and a temporary directory that goes when it ends`() {
        launchesOn(listOf("/usr/bin/env"))
        val printed = Collections.synchronizedList(mutableListOf<String>())
        val ended = CountDownLatch(1)

        val started =
            TenantContext.run(acme) {
                manager(projectRuns()).startSessionWithSink(sink(printed), "p", "IMPLEMENT", cleanup = { ended.countDown() })
            }

        assertThat(started).isTrue()
        assertThat(ended.await(10, TimeUnit.SECONDS)).isTrue()
        val environment =
            printed
                .joinToString("")
                .lines()
                .filter { '=' in it }
                .associate { it.substringBefore('=') to it.substringAfter('=') }
        assertThat(environment["HOME"]).isEqualTo(File(root, ".home").absolutePath)
        assertThat(environment["npm_config_cache"]).isEqualTo(File(root, ".home/.npm").absolutePath)
        assertThat(environment["GRADLE_USER_HOME"]).isEqualTo(File(root, ".gradle").absolutePath)
        val temp = File(requireNotNull(environment["TMPDIR"]))
        assertThat(temp.parentFile).isEqualTo(File(root, ".tmp"))
        // The cleanup hook ran: the caller's first, then the run's directory.
        assertThat(waitUntilGone(temp)).describedAs("$temp deleted once the session ended").isTrue()
    }

    @Test
    fun `a start that fails after the run was opened leaves no temporary directory behind`() {
        launchesOn(null)
        val printed = Collections.synchronizedList(mutableListOf<String>())

        val started = TenantContext.run(acme) { manager(projectRuns()).startSessionWithSink(sink(printed), "p", "IMPLEMENT") }

        assertThat(started).isFalse()
        assertThat(printed.joinToString("")).contains("ERROR: Fake could not start: no sign-in")
        assertThat(File(root, ".tmp").listFiles().orEmpty()).isEmpty()
    }

    @Test
    fun `a run that cannot be opened starts nothing and says why`() {
        launchesOn(listOf("true"))
        val printed = Collections.synchronizedList(mutableListOf<String>())
        val refusing =
            object : AgentRuns {
                override fun refusal(): String? = null

                override fun sandboxed(): Boolean = false

                override fun open(environment: MutableMap<String, String>) = throw IllegalStateException("Could not create the project's home")
            }

        val started = TenantContext.run(acme) { manager(refusing).startSessionWithSink(sink(printed), "p", "IMPLEMENT") }

        assertThat(started).isFalse()
        assertThat(printed.joinToString("")).contains("ERROR: the session could not be prepared: Could not create the project's home")
    }

    /**
     * A sandboxed run: the session starts what the run answers — here a stand-in bwrap that prints its arguments and runs the
     * command after `--` — says so in its log, and an abort stops no Gradle daemon: its PID namespace took them.
     */
    @Test
    fun `a sandboxed session starts bwrap with its layout, says so, and an abort leaves the Gradle daemons to the sandbox`() {
        launchesOn(listOf("/bin/sh", "-c", "echo inside; sleep 30"))
        val bwrap =
            File(base, "fake-bwrap").apply {
                writeText(
                    "#!/bin/sh\necho \"fake-bwrap \$*\"\nwhile [ \"\$#\" -gt 0 ] && [ \"\$1\" != \"--\" ]; do shift; done\nshift\nexec \"\$@\"\n",
                )
                setExecutable(true)
            }
        val temp = File(root, ".tmp/run").apply { mkdirs() }
        val layout =
            SandboxLayout(
                system = listOf(SystemPath.Directory("/usr")),
                tools = emptyList(),
                reposBase = base,
                projectRoot = root,
                rootProject = false,
                temp = temp,
                workDir = root,
            )
        val sandboxed =
            object : AgentRuns {
                override fun refusal(): String? = null

                override fun sandboxed(): Boolean = true

                override fun open(environment: MutableMap<String, String>) = AgentRun(temp, root, SandboxConfinement(bwrap.path, layout))
            }
        val daemons = mock(GradleDaemons::class.java)
        val printed = Collections.synchronizedList(mutableListOf<String>())
        val sink = sink(printed)
        val mgr = manager(sandboxed, daemons)

        assertThat(TenantContext.run(acme) { mgr.startSessionWithSink(sink, "p", "IMPLEMENT") }).isTrue()
        waitFor { printed.joinToString("").contains("inside") }
        mgr.abortSession(sink.key)

        val log = printed.joinToString("")
        assertThat(log).contains("--- in the session sandbox ---")
        assertThat(log).contains("fake-bwrap --unshare-user --unshare-pid --unshare-ipc --unshare-uts --die-with-parent --new-session")
        assertThat(log).contains("--bind ${temp.absolutePath} /tmp --bind ${root.absolutePath} ${root.absolutePath} --chdir ${root.absolutePath}")
        verifyNoInteractions(daemons)
        assertThat(waitUntilGone(temp)).describedAs("the run's directory goes with the aborted session").isTrue()
    }

    private fun waitFor(condition: () -> Boolean) {
        repeat(100) {
            if (condition()) return
            Thread.sleep(100)
        }
        throw AssertionError("timed out")
    }

    private fun waitUntilGone(file: File): Boolean {
        repeat(50) {
            if (!file.exists()) return true
            Thread.sleep(100)
        }
        return !file.exists()
    }
}
