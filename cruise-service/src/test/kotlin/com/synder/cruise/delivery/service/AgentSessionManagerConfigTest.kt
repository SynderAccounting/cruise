package com.synder.cruise.delivery.service

import com.synder.cruise.configuration.WebSocketEventPublisher
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.engine.EngineSelector
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.CredentialResolver
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension

/**
 * Concurrency-gate behavior of the session manager. The per-engine argv is covered by the engine
 * unit tests (e.g. ClaudeEngineTest); these tests assert the manager refuses to launch when the
 * concurrency slot is full — which happens before any engine is resolved.
 */
@ExtendWith(MockitoExtension::class)
class AgentSessionManagerConfigTest {
    @Mock
    lateinit var taskRepository: DeliveryTaskRepository

    @Mock
    lateinit var wsPublisher: WebSocketEventPublisher

    @Mock
    lateinit var credentialResolver: CredentialResolver

    @Mock
    lateinit var settingsResolver: DeliverySettingsResolver

    @Mock
    lateinit var engineSelector: EngineSelector

    @Mock
    lateinit var buildEnvironment: AgentBuildEnvironment

    private lateinit var manager: AgentSessionManager

    @BeforeEach
    fun setUp() {
        val taskLog = taskLogSpy(taskRepository)
        manager =
            AgentSessionManager(
                taskWriter(taskRepository),
                wsPublisher,
                credentialResolver,
                settingsResolver,
                engineSelector,
                PhaseTimeline(taskWriter(taskRepository), taskLog),
                buildEnvironment,
                taskLog,
                org.mockito.Mockito.mock(com.synder.cruise.delivery.service.LocalSessionPolicy::class.java),
            )
    }

    @Test
    fun `startSession refuses when active sessions equals resolver-configured limit`() {
        // Resolver returns a limit of 1 — only one concurrent session allowed.
        `when`(settingsResolver.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(1)

        // Insert ONE stub session directly into the internal map using a mocked Process (no OS process).
        val existingId = UUID.randomUUID()
        manager.activeSessions[existingId] = AgentSession(existingId, mock(Process::class.java), Thread.currentThread(), null)

        // With the slot full, startSession must return false without spawning any process.
        val newId = UUID.randomUUID()
        val result = manager.startSession(newId, "do the thing", null, "RESEARCH")

        assertFalse(result, "startSession should refuse when active sessions reach the resolver-configured limit")
    }

    @Test
    fun `startSessionWithSink also honors the concurrency limit (no process spawned)`() {
        `when`(settingsResolver.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(1)
        manager.activeSessions[UUID.randomUUID()] =
            AgentSession(UUID.randomUUID(), mock(Process::class.java), Thread.currentThread(), null)

        val sink =
            object : SessionSink {
                override val key: UUID = UUID.randomUUID()
                override val workingDir: String? = null
                override val wsChannelId: String? = null

                override fun onStart() {}

                override fun onStartFailure() {}

                override fun appendLog(text: String) {}

                override fun onFinish(success: Boolean) {}
            }

        assertFalse(
            manager.startSessionWithSink(sink, "do the thing", "BugFix"),
            "startSessionWithSink should refuse when the slot is full",
        )
    }
}
