package com.synder.cruise.delivery.execution

import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.engine.AgentEngine
import com.synder.cruise.delivery.engine.AuthMethod
import com.synder.cruise.delivery.engine.EngineChoice
import com.synder.cruise.delivery.engine.EngineId
import com.synder.cruise.delivery.engine.EngineSelector
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.delivery.service.AgentSessionManager
import com.synder.cruise.delivery.service.SessionLaunch
import com.synder.cruise.delivery.service.SessionSink
import com.synder.cruise.delivery.snapshot.RunFacts
import com.synder.cruise.delivery.snapshot.domain.SnapshotReason
import com.synder.cruise.delivery.snapshot.domain.TaskSettingsSnapshot
import com.synder.cruise.delivery.snapshot.service.TaskSettingsSnapshotsService
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.shared.jpa.BaseEntity
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

/**
 * What a local run's record says it ran on: the task's snapshot version, the engine choice the session is
 * launched with — resolved once, for both — and its run facts, the model its CLI reports among them.
 */
class LocalPhaseExecutorRunRecordTest {
    private val sessions = mock(AgentSessionManager::class.java)
    private val executions = mock(PhaseExecutionRepository::class.java)
    private val selector = mock(EngineSelector::class.java)
    private val snapshots = mock(TaskSettingsSnapshotsService::class.java)
    private val facts = mock(RunFacts::class.java)
    private val saved = mutableListOf<PhaseExecution>()
    private val taskId = UUID.randomUUID()

    /** The pin each start call carried to the session manager, in order. */
    private val pinned = mutableListOf<SessionLaunch?>()

    private val engine =
        object : AgentEngine {
            override val id = EngineId.CLAUDE.id
            override val displayName = "Claude"
            override val modelsSetting = "delivery.test-models"
            override val supportedAuth = listOf(AuthMethod.SUBSCRIPTION)
            override val apiKeyEnvVar: String? = null

            override fun buildCommand(
                prompt: String,
                model: String?,
                maxTurns: Int,
            ) = listOf("claude")

            override fun formatOutputLine(rawLine: String) = rawLine

            override fun injectAuthEnv(
                env: MutableMap<String, String>,
                creds: CredentialResolver,
                method: AuthMethod,
            ) = Unit
        }

    @BeforeEach
    fun stub() {
        `when`(
            selector.resolve(ArgumentMatchers.eq(taskId) ?: taskId, ArgumentMatchers.anyString()),
        ).thenReturn(EngineChoice(engine, "opus", AuthMethod.SUBSCRIPTION))
        `when`(executions.save(ArgumentMatchers.any(PhaseExecution::class.java))).thenAnswer {
            (it.arguments[0] as PhaseExecution).also { record ->
                if (record.id == null) {
                    BaseEntity::class.java
                        .getDeclaredField("id")
                        .apply { isAccessible = true }
                        .set(record, UUID.randomUUID())
                }
                if (record !in saved) saved += record
            }
        }
        `when`(
            sessions.startSession(
                anyUuid(),
                ArgumentMatchers.anyString(),
                ArgumentMatchers.nullable(String::class.java),
                ArgumentMatchers.anyString(),
                ArgumentMatchers.any(),
                ArgumentMatchers.anyBoolean(),
                ArgumentMatchers.anyList(),
                ArgumentMatchers.nullable(PhaseStatus::class.java),
                ArgumentMatchers.any(),
                ArgumentMatchers.any(),
            ),
        ).thenAnswer { inv ->
            pinned += inv.arguments.filterIsInstance<SessionLaunch>().singleOrNull()
            true
        }
    }

    private fun executor() = LocalPhaseExecutor(sessions, executions, selector, taskSettingsSnapshotsService = snapshots, runFacts = facts)

    private fun spec() =
        ExecutionSpec(
            kind = ExecutionKind.PHASE,
            taskId = taskId,
            issueKey = "ACME-62",
            phaseKey = "IMPLEMENT",
            prompt = "do the thing",
            workingDir = ".worktrees/x/backend",
            repo = "backend",
        )

    @Test
    fun `the record carries the version of the task's snapshot, written first for a task under way`() {
        `when`(snapshots.ensureSnapshot(taskId)).thenReturn(TaskSettingsSnapshot(taskId, 3, SnapshotReason.MID_TASK, "{}", "{}"))

        assertThat(executor().startForTask(spec())).isTrue()

        assertThat(saved.single().settingsVersion).isEqualTo(3)
    }

    /** A snapshot is a record of the run, not a condition of it. */
    @Test
    fun `a snapshot that could not be written leaves the record without a version, and the run starts`() {
        `when`(snapshots.ensureSnapshot(taskId)).thenReturn(null)

        assertThat(executor().startForTask(spec())).isTrue()

        assertThat(saved.single().settingsVersion).isNull()
    }

    @Test
    fun `the session is launched on the very choice the record was stamped with, resolved once`() {
        executor().startForTask(spec())

        val record = saved.single()
        val pin = pinned.single()!!
        assertThat(pin.choice.engine.id).isEqualTo(record.engineId)
        assertThat(pin.choice.model).isEqualTo(record.model)
        assertThat(pin.choice.authMethod.name).isEqualTo(record.authMethod)
        verify(selector, times(1)).resolve(taskId, "IMPLEMENT")
    }

    /** A hand-over's read-only choice is resolved once too: the record names the engine its read-only session runs on. */
    @Test
    fun `a read-only run is launched on the read-only choice its record was stamped with`() {
        val readOnly = EngineChoice(engine, "sonnet", AuthMethod.SUBSCRIPTION)
        `when`(sessions.readOnlyChoice(taskId, "REVIEW")).thenReturn(readOnly)
        `when`(
            sessions.startReadOnlySessionWithSink(
                ArgumentMatchers.any(SessionSink::class.java) ?: sink(),
                ArgumentMatchers.anyString(),
                ArgumentMatchers.anyString(),
                ArgumentMatchers.anyList(),
                ArgumentMatchers.any(),
                ArgumentMatchers.any(),
                ArgumentMatchers.any(),
            ),
        ).thenAnswer { inv ->
            pinned += inv.arguments.filterIsInstance<SessionLaunch>().singleOrNull()
            true
        }

        executor().startWithSink(spec().copy(kind = ExecutionKind.QA_HANDOVER, phaseKey = "REVIEW", readOnly = true), sink())

        assertThat(pinned.single()!!.choice).isSameAs(readOnly)
        assertThat(saved.single().model).isEqualTo("sonnet")
        verify(sessions, times(1)).readOnlyChoice(taskId, "REVIEW")
    }

    @Test
    fun `the record is written with the run's facts, worked out from its snapshot and the choice it launches on`() {
        val snapshot = TaskSettingsSnapshot(taskId, 1, SnapshotReason.START, "{}", "{}")
        `when`(snapshots.ensureSnapshot(taskId)).thenReturn(snapshot)
        `when`(
            facts.forLocalRun(
                ArgumentMatchers.same(snapshot) ?: snapshot,
                ArgumentMatchers.eq(false),
                ArgumentMatchers.any(EngineChoice::class.java) ?: EngineChoice(engine, null, AuthMethod.SUBSCRIPTION),
            ),
        ).thenReturn("""{"sandbox":false}""")

        executor().startForTask(spec())

        assertThat(saved.single().runFacts).isEqualTo("""{"sandbox":false}""")
        verify(facts).forLocalRun(snapshot, false, pinned.single()!!.choice)
    }

    @Test
    fun `the model the session's CLI reports is kept on its record`() {
        executor().startForTask(spec())

        pinned.single()!!.onReportedModel!!.invoke("claude-opus-4-1")

        verify(facts).reportedModel(saved.single().id!!, "claude-opus-4-1")
    }

    private fun sink(): SessionSink =
        object : SessionSink {
            override val key: UUID = UUID.randomUUID()
            override val workingDir: String? = null
            override val wsChannelId: String? = null

            override fun onStart() = Unit

            override fun onStartFailure() = Unit

            override fun appendLog(text: String) = Unit

            override fun onFinish(success: Boolean) = Unit
        }

    private companion object {
        fun anyUuid(): UUID = ArgumentMatchers.any(UUID::class.java) ?: UUID(0, 0)
    }
}
