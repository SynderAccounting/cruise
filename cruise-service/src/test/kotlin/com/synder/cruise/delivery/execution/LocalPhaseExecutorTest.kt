package com.synder.cruise.delivery.execution

import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.engine.AgentEngine
import com.synder.cruise.delivery.engine.AuthMethod
import com.synder.cruise.delivery.engine.EngineChoice
import com.synder.cruise.delivery.engine.EngineId
import com.synder.cruise.delivery.engine.EngineSelector
import com.synder.cruise.delivery.prompts.PromptSource
import com.synder.cruise.delivery.prompts.TemplateUse
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.delivery.service.AgentSessionManager
import com.synder.cruise.delivery.service.SessionOutcome
import com.synder.cruise.delivery.service.SessionSink
import com.synder.cruise.integration.CredentialResolver
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.ArgumentMatchers.nullable
import org.mockito.Mock
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

/** Kotlin-safe matcher wrappers: ArgumentMatchers.any() returns null in Java interop but Mockito still intercepts. */
private fun anyUuid(): UUID = any(UUID::class.java) ?: UUID(0, 0)

private fun <T> eqTo(value: T): T = eq(value) ?: value

private fun anyExecutionKind(): ExecutionKind = any(ExecutionKind::class.java) ?: ExecutionKind.PHASE

private fun anySessionSink(): SessionSink = any(SessionSink::class.java) ?: fakeSink()

/** A no-op [SessionSink] — fresh instance per call, standing in for a real task/bug-fix sink. */
private fun fakeSink(): SessionSink =
    object : SessionSink {
        override val key: UUID = UUID.randomUUID()
        override val workingDir: String? = null
        override val wsChannelId: String? = null

        override fun onStart() = Unit

        override fun onStartFailure() = Unit

        override fun appendLog(text: String) = Unit

        override fun onFinish(success: Boolean) = Unit
    }

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LocalPhaseExecutorTest {
    @Mock lateinit var agentSessionManager: AgentSessionManager

    @Mock lateinit var executionRepository: PhaseExecutionRepository

    @Mock lateinit var engineSelector: EngineSelector

    private val saved = mutableListOf<PhaseExecution>()

    private val fakeEngine =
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
    fun stubCollaborators() {
        saved.clear()
        `when`(engineSelector.resolve(anyUuid(), anyString())).thenReturn(EngineChoice(fakeEngine, "opus", AuthMethod.SUBSCRIPTION))
        `when`(executionRepository.save(any(PhaseExecution::class.java))).thenAnswer {
            val record = it.arguments[0] as PhaseExecution
            if (record !in saved) saved.add(record)
            record
        }
        `when`(
            executionRepository.countByTaskIdAndKindAndPhaseKeyAndRepo(
                anyUuid(),
                anyExecutionKind(),
                anyString(),
                nullable(String::class.java),
            ),
        ).thenReturn(0L)
    }

    private fun executor() = LocalPhaseExecutor(agentSessionManager, executionRepository, engineSelector)

    private fun spec() =
        ExecutionSpec(
            kind = ExecutionKind.PHASE,
            taskId = UUID.randomUUID(),
            issueKey = "DEV-231",
            phaseKey = "IMPLEMENT",
            prompt = "do the thing",
            workingDir = ".worktrees/x/backend",
            repo = "backend",
            branch = "DEV-231-ai",
        )

    /** Stubs the task-path start; [fire] is the terminal outcome the fake session ends with (null = still running). */
    private fun stubTaskStart(
        result: Boolean,
        fire: SessionOutcome? = null,
    ) {
        `when`(
            agentSessionManager.startSession(
                anyUuid(),
                anyString(),
                nullable(String::class.java),
                anyString(),
                any(),
                anyBoolean(),
                anyList(),
                nullable(PhaseStatus::class.java),
                any(),
                any(),
            ),
        ).thenAnswer { inv ->
            if (result && fire != null) {
                @Suppress("UNCHECKED_CAST")
                (inv.arguments[4] as ((SessionOutcome) -> Unit)?)?.invoke(fire)
            }
            result
        }
    }

    /**
     * The exact prompt of every run is kept with it, and which templates went into it — a phase's and a side session's
     * alike — before the session starts, so a session that never starts takes it with its record.
     */
    @Test
    fun `the prompt and its templates are kept with the run, for a phase and a side session alike`() {
        stubTaskStart(result = true)
        val prompts = mock(SessionPrompts::class.java)
        val executor = LocalPhaseExecutor(agentSessionManager, executionRepository, engineSelector, prompts)
        val phase =
            spec().copy(
                promptTemplates =
                    mapOf("IMPLEMENT" to TemplateUse(PromptSource.ORG, 1), "PROJECT_RULES" to TemplateUse(PromptSource.PROJECT, 3)),
            )
        val side =
            spec().copy(
                kind = ExecutionKind.REVIEW_REWORK,
                prompt = "fix the CI",
                promptTemplates = mapOf("PROJECT_RULES" to TemplateUse(PromptSource.BUILTIN, null)),
            )

        executor.startForTask(phase)
        executor.startForTask(side)

        verify(prompts).record(saved[0], phase)
        verify(prompts).record(saved[1], side)
    }

    /** Recovery reads it back: the status a lost side session gives back, and none for a phase's own run. */
    @Test
    fun `a side session's record keeps the status it borrowed, and a phase's own run none`() {
        stubTaskStart(result = true)

        executor().startForTask(spec().copy(kind = ExecutionKind.REVIEW_REWORK, returnStatus = PhaseStatus.PENDING))
        executor().startForTask(spec())

        assertEquals(listOf(PhaseStatus.PENDING, null), saved.map { it.returnStatus })
    }

    @Test
    fun `startForTask opens a RUNNING record with the resolved engine and delegates`() {
        stubTaskStart(result = true)

        val started = executor().startForTask(spec())

        assertTrue(started)
        assertEquals(1, saved.size)
        val record = saved.single()
        assertEquals(ExecutionState.RUNNING, record.state)
        assertEquals("local", record.workerId)
        assertEquals(EngineId.CLAUDE.id, record.engineId)
        assertEquals("opus", record.model)
        assertEquals("SUBSCRIPTION", record.authMethod)
        assertEquals(ExecutionKind.PHASE, record.kind)
        assertEquals(1, record.attempt)
        assertNotNull(record.startedAt)
        assertNull(record.finishedAt)
    }

    /** A start accepted earlier holds its task's slot; the session it was prepared for runs in that slot. */
    @Test
    fun `a spec that holds a reserved slot launches in it`() {
        stubTaskStart(result = true)
        val spec = spec().copy(reserved = true)

        executor().startForTask(spec)

        verify(agentSessionManager).startSession(
            eqTo(spec.taskId),
            anyString(),
            nullable(String::class.java),
            anyString(),
            any(),
            eqTo(true),
            anyList(),
            nullable(PhaseStatus::class.java),
            any(),
            any(),
        )
    }

    /** The status a side session borrowed is what its task gets back when Claude's limit ends the run. */
    @Test
    fun `the status a side session borrowed reaches its session`() {
        stubTaskStart(result = true)
        val spec = spec().copy(kind = ExecutionKind.REVIEW_REWORK, returnStatus = PhaseStatus.WAITING_APPROVAL)

        executor().startForTask(spec)

        verify(agentSessionManager).startSession(
            eqTo(spec.taskId),
            anyString(),
            nullable(String::class.java),
            anyString(),
            any(),
            anyBoolean(),
            anyList(),
            eqTo(PhaseStatus.WAITING_APPROVAL),
            any(),
            any(),
        )
    }

    @Test
    fun `a start the session manager refuses leaves no record`() {
        stubTaskStart(result = false)

        val started = executor().startForTask(spec())

        assertFalse(started)
        verify(executionRepository).delete(saved.single())
    }

    @Test
    fun `session success closes the record COMPLETED`() {
        stubTaskStart(result = true, fire = SessionOutcome.SUCCESS)

        executor().startForTask(spec())

        val record = saved.single()
        assertEquals(ExecutionState.COMPLETED, record.state)
        assertNotNull(record.finishedAt)
        verify(executionRepository, never()).delete(any(PhaseExecution::class.java))
    }

    @Test
    fun `session failure closes the record FAILED`() {
        stubTaskStart(result = true, fire = SessionOutcome.FAILURE)

        executor().startForTask(spec())

        assertEquals(ExecutionState.FAILED, saved.single().state)
    }

    @Test
    fun `a watchdog abort closes the record ABANDONED`() {
        stubTaskStart(result = true, fire = SessionOutcome.ABORTED)

        executor().startForTask(spec())

        assertEquals(ExecutionState.ABANDONED, saved.single().state)
    }

    @Test
    fun `attempt numbers successive runs of the same phase and repo`() {
        `when`(
            executionRepository.countByTaskIdAndKindAndPhaseKeyAndRepo(
                anyUuid(),
                anyExecutionKind(),
                anyString(),
                nullable(String::class.java),
            ),
        ).thenReturn(2L)
        stubTaskStart(result = true)

        executor().startForTask(spec())

        assertEquals(3, saved.single().attempt)
    }

    @Test
    fun `startWithSink chains the caller cleanup after the record update`() {
        `when`(
            agentSessionManager.startSessionWithSink(
                anySessionSink(),
                anyString(),
                anyString(),
                any(),
                anyList(),
                any(),
                any(),
            ),
        ).thenAnswer { inv ->
            @Suppress("UNCHECKED_CAST")
            (inv.arguments[3] as ((SessionOutcome) -> Unit)?)?.invoke(SessionOutcome.SUCCESS)
            true
        }
        var stateWhenCallerCleanupRan: ExecutionState? = null

        val started =
            executor().startWithSink(spec().copy(kind = ExecutionKind.BUGFIX, phaseKey = "BugFix"), fakeSink(), cleanup = {
                stateWhenCallerCleanupRan = saved.single().state
            })

        assertTrue(started)
        assertEquals(ExecutionState.COMPLETED, stateWhenCallerCleanupRan)
    }

    /** A hand-over must not write: its spec goes to the read-only launch, and the record names the engine that runs it. */
    @Test
    fun `a read-only spec starts a read-only session and stamps the record from the read-only choice`() {
        `when`(agentSessionManager.readOnlyChoice(anyUuid(), anyString())).thenReturn(EngineChoice(fakeEngine, "sonnet", AuthMethod.SUBSCRIPTION))
        `when`(
            agentSessionManager.startReadOnlySessionWithSink(
                anySessionSink(),
                anyString(),
                anyString(),
                eqTo(listOf("/repos/core")),
                any(),
                any(),
                any(),
            ),
        ).thenReturn(true)

        val started =
            executor().startWithSink(
                spec().copy(kind = ExecutionKind.QA_HANDOVER, phaseKey = "REVIEW", readOnly = true, readDirs = listOf("/repos/core")),
                fakeSink(),
            )

        assertTrue(started)
        verify(agentSessionManager, never()).startSessionWithSink(anySessionSink(), anyString(), anyString(), any(), anyList(), any(), any())
        assertEquals("sonnet", saved.single().model)
        assertEquals(ExecutionKind.QA_HANDOVER, saved.single().kind)
    }

    @Test
    fun `a refused startWithSink leaves no record`() {
        `when`(
            agentSessionManager.startSessionWithSink(
                anySessionSink(),
                anyString(),
                anyString(),
                any(),
                anyList(),
                any(),
                any(),
            ),
        ).thenReturn(false) // refused outright — no cleanup ever fires

        val started =
            executor().startWithSink(spec().copy(kind = ExecutionKind.BUGFIX, phaseKey = "BugFix"), fakeSink())

        assertFalse(started)
        verify(executionRepository).delete(saved.single())
    }

    @Test
    fun `a save failure while closing the record does not block the caller cleanup`() {
        var saveCalls = 0
        `when`(executionRepository.save(any(PhaseExecution::class.java))).thenAnswer {
            saveCalls++
            val record = it.arguments[0] as PhaseExecution
            // 1st save = openRecord; 2nd = the closing save inside closeRecord — that's the one that must not
            // stop the caller's own cleanup from running.
            if (saveCalls == 2) throw RuntimeException("db down")
            if (record !in saved) saved.add(record)
            record
        }
        `when`(
            agentSessionManager.startSessionWithSink(
                anySessionSink(),
                anyString(),
                anyString(),
                any(),
                anyList(),
                any(),
                any(),
            ),
        ).thenAnswer { inv ->
            @Suppress("UNCHECKED_CAST")
            (inv.arguments[3] as ((SessionOutcome) -> Unit)?)?.invoke(SessionOutcome.SUCCESS)
            true
        }
        var callerCleanupRan = false

        val started =
            executor().startWithSink(spec().copy(kind = ExecutionKind.BUGFIX, phaseKey = "BugFix"), fakeSink(), cleanup = {
                callerCleanupRan = true
            })

        assertTrue(started)
        assertTrue(callerCleanupRan)
    }
}
