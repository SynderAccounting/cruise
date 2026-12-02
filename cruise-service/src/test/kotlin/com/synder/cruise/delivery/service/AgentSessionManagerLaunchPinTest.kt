package com.synder.cruise.delivery.service

import com.synder.cruise.configuration.WebSocketEventPublisher
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.engine.AgentEngine
import com.synder.cruise.delivery.engine.AuthMethod
import com.synder.cruise.delivery.engine.EngineChoice
import com.synder.cruise.delivery.engine.EngineSelector
import com.synder.cruise.delivery.process.AgentRun
import com.synder.cruise.delivery.process.AgentRuns
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.skills.domain.RunSkills
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.io.File
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

/**
 * One engine choice per launch: a launch its record's opener pinned a choice for runs on that choice and resolves
 * none of its own; a launch nobody pinned resolves its own, as before. And the model the run's CLI reports reaches whoever
 * the pin names, once.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AgentSessionManagerLaunchPinTest {
    @Mock lateinit var taskRepository: DeliveryTaskRepository

    @Mock lateinit var wsPublisher: WebSocketEventPublisher

    @Mock lateinit var credentialResolver: CredentialResolver

    @Mock lateinit var settings: DeliverySettingsResolver

    @Mock lateinit var engineSelector: EngineSelector

    @Mock lateinit var localSessions: LocalSessionPolicy

    @TempDir lateinit var base: File

    private val acme = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme-web")

    @BeforeEach
    fun stub() {
        `when`(settings.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(2)
        `when`(settings.getInt(DeliverySettingKeys.MAX_TURNS_PER_PHASE, 100)).thenReturn(100)
        `when`(settings.getString(anyString(), anyString())).thenAnswer { invocation ->
            if (invocation.getArgument<String>(0) == DeliverySettingKeys.REPOS_BASE_PATH) base.path else invocation.getArgument(1)
        }
        `when`(engineSelector.resolveLive(anyString())).thenReturn(EngineChoice(EchoEngine("resolved"), null, AuthMethod.SUBSCRIPTION))
    }

    private fun manager(runs: AgentRuns = AgentRuns.UNCONFINED): AgentSessionManager {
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
            GradleDaemons(),
            runs,
        )
    }

    /** The reading of the project's skills a phase's prompt was written with is the one its run's links and sandbox are made from. */
    @Test
    fun `a pinned launch opens its run with the reading of the project's skills its prompt was written with`() {
        val ended = CountDownLatch(1)
        val given = Collections.synchronizedList(mutableListOf<RunSkills?>())
        val runs =
            object : AgentRuns by AgentRuns.UNCONFINED {
                override fun open(
                    environment: MutableMap<String, String>,
                    skills: RunSkills?,
                ): AgentRun = AgentRuns.UNCONFINED.open(environment).also { given += skills }
            }
        val read = RunSkills(emptyList(), runTests = false)
        val pinned = EngineChoice(EchoEngine("pinned"), null, AuthMethod.SUBSCRIPTION)

        val started =
            TenantContext.run(acme) {
                manager(
                    runs,
                ).startSessionWithSink(sink(mutableListOf()), "p", "IMPLEMENT", cleanup = { ended.countDown() }, pinned = SessionLaunch(pinned, read))
            }

        assertThat(started).isTrue()
        assertThat(ended.await(10, TimeUnit.SECONDS)).isTrue()
        assertThat(given).containsExactly(read)
    }

    @Test
    fun `a pinned choice is the one the session runs on, and the launch resolves none`() {
        val log = Collections.synchronizedList(mutableListOf<String>())
        val ended = CountDownLatch(1)
        val pinned = EngineChoice(EchoEngine("pinned"), "opus", AuthMethod.SUBSCRIPTION)

        val started =
            TenantContext.run(acme) {
                manager().startSessionWithSink(sink(log), "p", "IMPLEMENT", cleanup = { ended.countDown() }, pinned = SessionLaunch(pinned))
            }

        assertThat(started).isTrue()
        assertThat(ended.await(10, TimeUnit.SECONDS)).isTrue()
        assertThat(log.joinToString("")).contains("--- pinned session started ---", "ran on pinned opus").doesNotContain("resolved")
        verify(engineSelector, never()).resolveLive(anyString())
    }

    @Test
    fun `a launch nobody pinned resolves its own choice`() {
        val log = Collections.synchronizedList(mutableListOf<String>())
        val ended = CountDownLatch(1)

        val started = TenantContext.run(acme) { manager().startSessionWithSink(sink(log), "p", "IMPLEMENT", cleanup = { ended.countDown() }) }

        assertThat(started).isTrue()
        assertThat(ended.await(10, TimeUnit.SECONDS)).isTrue()
        assertThat(log.joinToString("")).contains("--- resolved session started ---", "ran on resolved default")
        verify(engineSelector).resolveLive("IMPLEMENT")
    }

    @Test
    fun `the model the CLI reports is told to the pin's listener once, and the log is as it was`() {
        val log = Collections.synchronizedList(mutableListOf<String>())
        val heard = Collections.synchronizedList(mutableListOf<String>())
        val ended = CountDownLatch(1)
        val pinned = EngineChoice(ReportingEngine(), null, AuthMethod.SUBSCRIPTION)

        val started =
            TenantContext.run(acme) {
                manager().startSessionWithSink(
                    sink(log),
                    "p",
                    "IMPLEMENT",
                    cleanup = { ended.countDown() },
                    pinned = SessionLaunch(pinned) { heard += it },
                )
            }

        assertThat(started).isTrue()
        assertThat(ended.await(10, TimeUnit.SECONDS)).isTrue()
        assertThat(heard).containsExactly("model-a")
        assertThat(log.joinToString("")).contains("working\n", "MODEL model-a\n", "MODEL model-b\n")
    }

    /** An engine whose "CLI" prints which engine and model it is. */
    private class EchoEngine(
        name: String,
    ) : AgentEngine {
        override val id = name
        override val displayName = name
        override val modelsSetting = "delivery.test-models"
        override val supportedAuth = listOf(AuthMethod.SUBSCRIPTION)
        override val apiKeyEnvVar: String? = null

        override fun buildCommand(
            prompt: String,
            model: String?,
            maxTurns: Int,
        ): List<String> = listOf("/bin/echo", "ran on $id ${model ?: "default"}")

        override fun formatOutputLine(rawLine: String): String = rawLine

        override fun injectAuthEnv(
            env: MutableMap<String, String>,
            creds: CredentialResolver,
            method: AuthMethod,
        ) = Unit
    }

    /** An engine whose "CLI" prints a line, then two lines that each name a model; it reports the model a line names. */
    private class ReportingEngine : AgentEngine {
        override val id = "reporting"
        override val displayName = "Reporting"
        override val modelsSetting = "delivery.test-models"
        override val supportedAuth = listOf(AuthMethod.SUBSCRIPTION)
        override val apiKeyEnvVar: String? = null

        override fun buildCommand(
            prompt: String,
            model: String?,
            maxTurns: Int,
        ): List<String> = listOf("/bin/sh", "-c", "echo working; echo 'MODEL model-a'; echo 'MODEL model-b'")

        override fun reportedModel(rawLine: String): String? = rawLine.removePrefix("MODEL ").takeIf { it != rawLine }

        override fun formatOutputLine(rawLine: String): String = rawLine

        override fun injectAuthEnv(
            env: MutableMap<String, String>,
            creds: CredentialResolver,
            method: AuthMethod,
        ) = Unit
    }

    private fun sink(log: MutableList<String>) =
        object : SessionSink {
            override val key: UUID = UUID.randomUUID()
            override val workingDir: String? = null
            override val wsChannelId: String? = null

            override fun onStart() {}

            override fun onStartFailure() {}

            override fun appendLog(text: String) {
                log += text
            }

            override fun onFinish(success: Boolean) {}
        }
}
