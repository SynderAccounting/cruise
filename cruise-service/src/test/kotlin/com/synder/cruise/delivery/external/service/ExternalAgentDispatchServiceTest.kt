package com.synder.cruise.delivery.external.service

import com.synder.cruise.configuration.JacksonConfiguration
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.docs.DocumentStorageTargets
import com.synder.cruise.delivery.docs.PhaseDocumentReader
import com.synder.cruise.delivery.docs.PhaseDocumentStore
import com.synder.cruise.delivery.domain.AgentStatus
import com.synder.cruise.delivery.domain.DeliveryAgent
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryPhaseTiming
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionMode
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.dto.AgentFeedback
import com.synder.cruise.delivery.dto.FeedbackSource
import com.synder.cruise.delivery.external.ReworkModes
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.delivery.service.PhaseGuidance
import com.synder.cruise.delivery.service.PhaseTimeline
import com.synder.cruise.delivery.service.RepoTargetTeardownService
import com.synder.cruise.delivery.service.TaskGitHubIdentityService
import com.synder.cruise.delivery.service.taskLogSpy
import com.synder.cruise.delivery.service.taskWriter
import com.synder.cruise.delivery.service.textAppendedTo
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.github.GitHubAccessProbe
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.UserTokenService
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.sources.collector.domain.SnapshotTrigger
import com.synder.cruise.sources.collector.domain.SourceSnapshot
import com.synder.cruise.sources.collector.service.SnapshotReadingService
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.time.Instant
import java.util.Optional
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers
import org.mockito.ArgumentMatchers.anyCollection
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyMap
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.atLeastOnce
import org.mockito.Mockito.lenient
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

private fun <T> anyOfType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

private fun <T> eqTo(value: T): T = ArgumentMatchers.eq(value) ?: value

/**
 * The seam every hand-back to an agent goes through: what a run is asked (its mode and request), who may take it, and
 * the one git step it costs — the branch made sure of on origin through the API, never pushed from the portal's copy.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ExternalAgentDispatchServiceTest {
    @Mock lateinit var executionRepository: PhaseExecutionRepository

    // The database as dispatch sees it: what the task writer loads ([stored]), and what TaskLog writes to.
    @Mock lateinit var taskRepository: DeliveryTaskRepository

    /**
     * The task as the database holds it, by id — what the task writer loads. The very task a test built, unless
     * [asItIsNow] put another copy there: in the application the copy a dispatch is handed was loaded before it, and
     * nobody saves it, so what dispatch decides about the task has to land on this one.
     */
    private val stored = mutableMapOf<UUID, DeliveryTask>()

    @Mock lateinit var settings: DeliverySettingsResolver

    @Mock lateinit var credentialResolver: CredentialResolver

    @Mock lateinit var userTokenService: UserTokenService

    @Mock lateinit var userRepository: UserRepository

    @Mock lateinit var gitHubClient: GitHubClient

    @Mock lateinit var documentReader: PhaseDocumentReader

    @Mock lateinit var documentStore: PhaseDocumentStore

    @Mock lateinit var storageTargets: DocumentStorageTargets

    @Mock lateinit var agentRepository: DeliveryAgentRepository

    @Mock lateinit var repoTargetTeardownService: RepoTargetTeardownService

    private val mapper = JacksonConfiguration().objectMapper()

    private lateinit var externalAgentDispatchService: ExternalAgentDispatchService

    private val taskLog by lazy { taskLogSpy(taskRepository) }

    /** The service under test; [snapshotReading] decides whether a phase reads its task's snapshot (null: none does). */
    private fun externalAgentDispatchService(snapshotReading: SnapshotReadingService? = null) =
        ExternalAgentDispatchService(
            executionRepository,
            settings,
            // A real identity over mocked stores: `onBehalfOfOwner` takes the block to run, and a mocked
            // TaskGitHubIdentityService would return null instead of running it — the handoff would vanish.
            TaskGitHubIdentityService(
                userTokenService,
                userRepository,
                gitHubClient,
                Mockito.mock(GitHubAccessProbe::class.java),
                credentialResolver,
                com.synder.cruise.delivery.service.everyoneReaches,
                Mockito.mock(ProjectRepository::class.java),
            ),
            // Real over a mock: the phase clock is part of what dispatch is expected to do.
            PhaseTimeline(taskWriter(taskRepository), taskLog),
            gitHubClient,
            documentReader,
            documentStore,
            storageTargets,
            // Real over a mocked registry: who takes a rework is the policy's answer, not a stub's.
            PhaseExecutorPolicyService(settings, agentRepository),
            mapper,
            repoTargetTeardownService,
            taskLog,
            taskWriter(taskRepository),
            snapshotReading,
        )

    @BeforeEach
    fun setUp() {
        externalAgentDispatchService = externalAgentDispatchService()
        `when`(settings.getString(anyString(), anyString())).thenAnswer { it.arguments[1] }
        lenient().`when`(settings.getInt(anyString(), anyInt())).thenAnswer { it.arguments[1] }
        // The base branch has no default: a project names it.
        Mockito.lenient().`when`(settings.getString(DeliverySettingKeys.BASE_BRANCH, "")).thenReturn("production")
        // The GitHub organization has no default: a hand-off makes the branch in it.
        lenient().`when`(settings.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("acme-org")
        `when`(executionRepository.save(anyOfType(PhaseExecution::class.java))).thenAnswer { it.arguments[0] }
        // The lease sweep's abandon finds the run still claimed and expired, unless a test says it was renewed or ended.
        `when`(executionRepository.abandonExpiredLease(anyOfType(UUID::class.java), anyString(), anyOfType(Instant::class.java))).thenReturn(1)
        `when`(
            executionRepository.countByTaskIdAndKindAndPhaseKeyAndRepo(
                anyOfType(UUID::class.java),
                anyOfType(ExecutionKind::class.java),
                anyString(),
                anyString(),
            ),
        ).thenReturn(0L)
        `when`(storageTargets.git()).thenReturn(true)
        `when`(documentReader.read(anyString(), anyString(), anyString(), anyCollection())).thenReturn(linkedMapOf("research.md" to "# R"))
        `when`(gitHubClient.branchExists(anyString(), anyString(), anyString())).thenReturn(false)
        `when`(gitHubClient.createBranchWithFiles(anyString(), anyString(), anyString(), anyString(), anyMap(), anyString())).thenReturn("c0ffee")
        `when`(agentRepository.findAll()).thenReturn(emptyList())
        `when`(taskRepository.findById(anyOfType(UUID::class.java))).thenAnswer { Optional.ofNullable(stored[it.arguments[0] as UUID]) }
    }

    private fun withTaskId(
        task: DeliveryTask,
        id: UUID = UUID.randomUUID(),
    ): DeliveryTask {
        val idField = BaseEntity::class.java.getDeclaredField("id")
        idField.isAccessible = true
        idField.set(task, id)
        return task
    }

    private fun task(phase: DeliveryPhase = DeliveryPhase.IMPLEMENT): DeliveryTask {
        val task = withTaskId(DeliveryTask(issueKey = "CRUISE-42", phase = phase, phaseStatus = PhaseStatus.PENDING))
        task.repoTargets =
            mutableListOf(
                DeliveryRepoTarget(taskId = task.id!!, repo = "backend", branch = "ai/CRUISE-42-x"),
                DeliveryRepoTarget(taskId = task.id!!, repo = "web", branch = "ai/CRUISE-42-x"),
            )
        stored[task.id!!] = task
        return task
    }

    /** Another copy of [task] in the database in its place: the task as it is now, which is not the copy a test hands over. */
    private fun asItIsNow(task: DeliveryTask): DeliveryTask {
        val now = withTaskId(DeliveryTask(issueKey = task.issueKey, phase = task.phase, phaseStatus = task.phaseStatus), task.id!!)
        now.repoTargets = task.repoTargets.map { DeliveryRepoTarget(taskId = task.id!!, repo = it.repo, branch = it.branch) }.toMutableList()
        stored[task.id!!] = now
        return now
    }

    private fun request(
        guidance: PhaseGuidance? = null,
        author: String? = null,
        fullRework: Boolean = false,
        assignment: ExecutorChoice = ExecutorChoice(external = true),
    ) = ExternalAgentDispatchService.PhaseRequest(guidance, author, fullRework, assignment)

    private fun execution(
        taskId: UUID?,
        state: ExecutionState = ExecutionState.CLAIMED,
        kind: ExecutionKind = ExecutionKind.PHASE,
        phaseKey: String = "IMPLEMENT",
        repo: String = "backend",
        attempt: Int = 1,
        guidance: String? = null,
        leaseExpiries: Int = 0,
    ) = PhaseExecution(
        taskId = taskId,
        kind = kind,
        issueKey = "CRUISE-42",
        repo = repo,
        branch = "ai/CRUISE-42-x",
        phaseKey = phaseKey,
        attempt = attempt,
        leaseExpiries = leaseExpiries,
        workerId = EXTERNAL_WORKER_ID,
        state = state,
        claimToken = "claim-token",
        leaseExpiresAt = Instant.now().minusSeconds(60),
        payloadGuidance = guidance,
    )

    private fun history(
        taskId: UUID,
        vararg runs: PhaseExecution,
    ) = `when`(executionRepository.findByTaskIdAndWorkerIdOrderByCreatedAtDesc(taskId, EXTERNAL_WORKER_ID)).thenReturn(runs.toList())

    private fun open(
        taskId: UUID,
        vararg runs: PhaseExecution,
    ) = `when`(
        executionRepository.findByTaskIdAndWorkerIdAndStateIn(taskId, EXTERNAL_WORKER_ID, listOf(ExecutionState.PENDING, ExecutionState.CLAIMED)),
    ).thenReturn(runs.toList())

    // ── IMPLEMENT's handoff ──────────────────────────────────────────────────────

    @Test
    fun `a first IMPLEMENT creates each missing branch through the API with the earlier documents and queues one INITIAL run`() {
        val task = task()

        val run = externalAgentDispatchService.requeuePhase(task, "backend", request())

        for (repo in listOf("backend", "web")) {
            verify(gitHubClient).createBranchWithFiles(
                "acme-org",
                repo,
                "ai/CRUISE-42-x",
                "production",
                mapOf("docs/CRUISE-42/research.md" to "# R"),
                "CRUISE-42: phase documents for the external agent",
            )
        }
        assertTrue(task.repoTargets.all { it.branchCreated })
        assertEquals(ExecutionMode.INITIAL, run.mode)
        assertEquals(ExecutionState.PENDING, run.state)
        assertEquals(ExecutionKind.PHASE, run.kind)
        assertEquals("backend", run.repo)
        assertEquals("IMPLEMENT", run.phaseKey)
        assertEquals(1, run.attempt)
        assertNull(run.payloadFeedback)
    }

    /** Asked for before the run is queued: an agent polling in between would be offered it with nothing collected yet. */
    @Test
    fun `a phase reading the snapshot asks for one before its run is queued, and the log says the run waits for it`() {
        val asked = SourceSnapshot(taskId = UUID.randomUUID(), number = 4, trigger = SnapshotTrigger.PHASE_START, requestedBy = "phase start")
        val reading =
            Mockito.mock(SnapshotReadingService::class.java) { call ->
                when (call.method.name) {
                    "askFor" -> asked
                    "waitSeconds" -> 300
                    else -> null
                }
            }
        val task = task()

        externalAgentDispatchService(reading).requeuePhase(task, "backend", request())

        val order = Mockito.inOrder(reading, executionRepository)
        order.verify(reading).askFor(task)
        order.verify(executionRepository, Mockito.atLeastOnce()).save(anyOfType(PhaseExecution::class.java))
        assertTrue(
            taskLog.textAppendedTo(task).contains(
                "--- sources: snapshot 4 of CRUISE-42 is being collected — agents are offered the run once it is, 300 s at most ---\n",
            ),
        )
    }

    @Test
    fun `a phase that asked for no snapshot says nothing about one`() {
        val task = task()

        externalAgentDispatchService(Mockito.mock(SnapshotReadingService::class.java)).requeuePhase(task, "backend", request())

        assertFalse(taskLog.textAppendedTo(task).contains("--- sources:"))
    }

    @Test
    fun `the handoff drops the portal's own copy of each branch, after keeping its documents`() {
        externalAgentDispatchService.requeuePhase(task(), "backend", request())

        verify(repoTargetTeardownService).teardown("backend", "ai/CRUISE-42-x", null, false)
        verify(repoTargetTeardownService).teardown("web", "ai/CRUISE-42-x", null, false)
        verify(gitHubClient, never()).deleteBranch(anyString(), anyString(), anyString())
    }

    @Test
    fun `a branch already on origin is left exactly as it is`() {
        `when`(gitHubClient.branchExists(anyString(), anyString(), anyString())).thenReturn(true)

        externalAgentDispatchService.requeuePhase(task(), "backend", request())

        verify(gitHubClient, never()).createBranchWithFiles(anyString(), anyString(), anyString(), anyString(), anyMap(), anyString())
    }

    @Test
    fun `with the branch not a storage target the branch is created without documents`() {
        `when`(storageTargets.git()).thenReturn(false)

        externalAgentDispatchService.requeuePhase(task(), "backend", request())

        verify(
            gitHubClient,
        ).createBranchWithFiles(
            "acme-org",
            "backend",
            "ai/CRUISE-42-x",
            "production",
            emptyMap(),
            "CRUISE-42: phase documents for the external agent",
        )
    }

    @Test
    fun `an earlier phase's document the store does not have yet is kept there`() {
        externalAgentDispatchService.requeuePhase(task(), "backend", request())

        verify(documentStore).saveOwnCopy("CRUISE-42", "backend", "research.md", "# R")
    }

    @Test
    fun `the handoff reads with the portal's token and creates the branch with the owner's`() {
        `when`(userTokenService.hasGithubTokenFor(ArgumentMatchers.eq("dev@acme.example") ?: "", ArgumentMatchers.any())).thenReturn(true)
        `when`(userTokenService.githubTokenFor(ArgumentMatchers.eq("dev@acme.example") ?: "", ArgumentMatchers.any())).thenReturn("ghp_dev")
        val readTokens = mutableListOf<String?>()
        val writeTokens = mutableListOf<String?>()
        `when`(gitHubClient.branchExists(anyString(), anyString(), anyString())).thenAnswer {
            readTokens += CredentialResolver.overrideOf("GITHUB_TOKEN")
            false
        }
        `when`(gitHubClient.createBranchWithFiles(anyString(), anyString(), anyString(), anyString(), anyMap(), anyString())).thenAnswer {
            writeTokens += CredentialResolver.overrideOf("GITHUB_TOKEN")
            "c0ffee"
        }

        externalAgentDispatchService.requeuePhase(task().apply { operatorEmail = "dev@acme.example" }, "backend", request())

        assertTrue(readTokens.all { it == null }, "reads go out as the portal: $readTokens")
        assertEquals(listOf("ghp_dev", "ghp_dev"), writeTokens)
    }

    @Test
    fun `a task with no owner still dispatches — the portal identity applies`() {
        val run = externalAgentDispatchService.requeuePhase(task().apply { startedBy = "jira-sync" }, "backend", request())

        assertEquals(ExecutionState.PENDING, run.state)
    }

    @Test
    fun `the handed branches are named on the task, so the handoff is visible`() {
        val task = task()

        externalAgentDispatchService.requeuePhase(task, "backend", request())

        val log = taskLog.textAppendedTo(task)
        assertTrue(log.contains("backend@ai/CRUISE-42-x (created with research.md)"), log)
        assertTrue(log.contains("web@ai/CRUISE-42-x"), log)
    }

    @Test
    fun `the phase clock starts at the handoff, on the task as it is now, so an external phase is timed like a local one`() {
        val task = task()
        val now = asItIsNow(task)

        externalAgentDispatchService.requeuePhase(task, "backend", request())

        val timing = now.phaseTimings.single()
        assertEquals(DeliveryPhase.IMPLEMENT, timing.phase)
        assertNotNull(timing.startedAt)
        assertNull(timing.completedAt)
    }

    @Test
    fun `a task that moved to another phase during the handoff gets no clock for a phase it is not in`() {
        val task = task()
        val now = asItIsNow(task).apply { phase = DeliveryPhase.REVIEW }

        externalAgentDispatchService.requeuePhase(task, "backend", request())

        assertTrue(now.phaseTimings.isEmpty())
    }

    @Test
    fun `the branches the handoff creates are recorded on the task as it is now, and one already on origin is not`() {
        `when`(gitHubClient.branchExists(anyString(), anyString(), anyString())).thenAnswer { it.arguments[1] == "web" }
        val task = task()
        val now = asItIsNow(task)

        externalAgentDispatchService.requeuePhase(task, "backend", request())

        assertTrue(now.repoTargets.single { it.repo == "backend" }.branchCreated)
        assertFalse(now.repoTargets.single { it.repo == "web" }.branchCreated)
    }

    @Test
    fun `a branch GitHub refuses to create aborts the dispatch and queues nothing`() {
        `when`(gitHubClient.createBranchWithFiles(anyString(), anyString(), anyString(), anyString(), anyMap(), anyString()))
            .thenThrow(RuntimeException("403 Resource not accessible"))

        assertThrows(RuntimeException::class.java) { externalAgentDispatchService.requeuePhase(task(), "backend", request()) }

        verify(executionRepository, never()).save(anyOfType(PhaseExecution::class.java))
    }

    // ── What a rework is asked, and who gets it ──────────────────────────────────

    @Test
    fun `Request Changes queues a REQUEST_CHANGES run carrying the operator's request`() {
        val task = task().apply { reworkRepos = "backend" }

        val run =
            externalAgentDispatchService.requeuePhase(
                task,
                "backend",
                request(PhaseGuidance.changes("add a test"), author = "dev@acme.example"),
            )

        assertEquals(ExecutionMode.REQUEST_CHANGES, run.mode)
        // The request travels in the feedback alone: a rework keeps nothing else.
        assertNull(run.payloadGuidance)
        val feedback = ReworkModes.decode(mapper, run.payloadFeedback)!!
        assertEquals(FeedbackSource.OPERATOR, feedback.source)
        assertEquals("add a test", feedback.text)
        assertEquals("dev@acme.example", feedback.author)
        assertEquals(listOf("backend"), feedback.repos)
    }

    @Test
    fun `a discarded attempt is queued as FULL_REWORK, its request in the feedback`() {
        val task = task()
        task.repoTargets.first().apply {
            prUrl = "https://github.com/acme-org/backend/pull/7519"
            attemptDiscarded = true
        }
        `when`(gitHubClient.branchExists(anyString(), anyString(), anyString())).thenReturn(true)

        val run =
            externalAgentDispatchService.requeuePhase(
                task,
                "backend",
                request(PhaseGuidance.changes("wrong approach"), author = "lead@acme.example", fullRework = true),
            )

        assertEquals(ExecutionMode.FULL_REWORK, run.mode)
        assertNull(run.payloadGuidance)
        assertEquals("wrong approach", ReworkModes.decode(mapper, run.payloadFeedback)!!.text)
    }

    @Test
    fun `a requeue abandons the task's active runs before it queues the new one`() {
        val task = task()
        val stale = execution(task.id)
        open(task.id!!, stale)

        externalAgentDispatchService.requeuePhase(task, "backend", request(PhaseGuidance.changes("again")))

        assertEquals(ExecutionState.ABANDONED, stale.state)
        assertNull(stale.claimToken)
    }

    @Test
    fun `a rework goes back to the agent that claimed the previous attempt`() {
        val task = task()
        `when`(agentRepository.findAll())
            .thenReturn(listOf(DeliveryAgent(name = "mac-1", ownerEmail = "a@acme.example", phases = "IMPLEMENT", status = AgentStatus.ACTIVE)))
        history(task.id!!, execution(task.id, state = ExecutionState.COMPLETED).apply { claimedBy = "mac-1" })

        val run = externalAgentDispatchService.requeuePhase(task, "backend", request(PhaseGuidance.changes("more")))

        assertEquals("mac-1", run.requiredAgent)
    }

    @Test
    fun `retry repeats the previous work order - its mode, its request and what it kept`() {
        val task = task()
        val previous =
            execution(task.id, state = ExecutionState.FAILED, guidance = "add a test").apply {
                mode = ExecutionMode.REQUEST_CHANGES
                payloadFeedback = ReworkModes.encode(mapper, AgentFeedback(source = FeedbackSource.OPERATOR, text = "add a test"))
            }
        history(task.id!!, previous)

        val run = externalAgentDispatchService.retryPhase(task, "backend", ExecutorChoice(external = true))

        assertEquals(ExecutionMode.REQUEST_CHANGES, run.mode)
        assertEquals("add a test", run.payloadGuidance)
        assertEquals("add a test", ReworkModes.decode(mapper, run.payloadFeedback)!!.text)
    }

    @Test
    fun `retry of a phase that never went out is a first start`() {
        val run = externalAgentDispatchService.retryPhase(task(), "backend", ExecutorChoice(external = true))

        assertEquals(ExecutionMode.INITIAL, run.mode)
        assertNull(run.payloadGuidance)
    }

    // ── The analysis phases ──────────────────────────────────────────────────────
    // Nothing is pushed and no branch is made: the document comes back through the API, and the branch appears
    // at IMPLEMENT's handoff.

    @Test
    fun `an analysis first start keeps its brief, asks nothing of GitHub, and has no feedback`() {
        val task = task(DeliveryPhase.RESEARCH)

        val run = externalAgentDispatchService.requeuePhase(task, "backend", request(PhaseGuidance.brief("from the chat")))

        assertEquals(ExecutionMode.INITIAL, run.mode)
        assertEquals("RESEARCH", run.phaseKey)
        assertEquals("from the chat", run.payloadGuidance)
        assertNull(run.payloadFeedback)
        verifyNoInteractions(gitHubClient)
    }

    @Test
    fun `an analysis change request is REQUEST_CHANGES and a full rework's relaunch is FULL_REWORK`() {
        assertEquals(
            ExecutionMode.REQUEST_CHANGES,
            externalAgentDispatchService.requeuePhase(task(DeliveryPhase.PLAN), "backend", request(PhaseGuidance.changes("split it"))).mode,
        )
        assertEquals(
            ExecutionMode.FULL_REWORK,
            externalAgentDispatchService.requeuePhase(task(DeliveryPhase.PLAN), "backend", request(fullRework = true)).mode,
        )
    }

    @Test
    fun `an analysis dispatch starts the phase clock on the task as it is now and says so in the log`() {
        val task = task(DeliveryPhase.DESIGN)
        val now = asItIsNow(task)

        externalAgentDispatchService.requeuePhase(task, "backend", request())

        assertNotNull(now.phaseTimings.find { it.phase == DeliveryPhase.DESIGN }?.startedAt)
        assertTrue(taskLog.textAppendedTo(task).contains("handed to an external analyst agent"))
        assertTrue(taskLog.textAppendedTo(task).contains("backend, web"))
    }

    @Test
    fun `an analysis dispatch refuses a task with no repositories in scope`() {
        val task = task(DeliveryPhase.RESEARCH).apply { repoTargets = mutableListOf() }

        assertThrows(IllegalStateException::class.java) { externalAgentDispatchService.requeuePhase(task, "backend", request()) }
    }

    // ── The GitHub organization gate ─────────────────────────────────────────────
    // Checked before anything else: a run dispatched with no organization set would otherwise sit PENDING and 409 on
    // every claim forever, instead of refusing the start.

    @Test
    fun `an external analysis start with no GitHub organization refuses before a snapshot is asked for, the clock starts or anything is queued`() {
        `when`(settings.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("")
        val task = task(DeliveryPhase.RESEARCH)
        val now = asItIsNow(task)
        val reading = Mockito.mock(SnapshotReadingService::class.java)

        assertThrows(IllegalStateException::class.java) { externalAgentDispatchService(reading).requeuePhase(task, "backend", request()) }

        verifyNoInteractions(reading)
        verify(executionRepository, never()).save(anyOfType(PhaseExecution::class.java))
        assertTrue(now.phaseTimings.isEmpty())
    }

    // ── Review rounds ────────────────────────────────────────────────────────────

    @Test
    fun `an operator's request on an agent-run REVIEW becomes one round per repository with a pull request`() {
        val task = task(DeliveryPhase.REVIEW)
        task.repoTargets.first().apply {
            prUrl = "https://github.com/acme-org/backend/pull/7"
            reviewCommentsHandled = 3
        }

        val rounds =
            externalAgentDispatchService.queueOperatorRounds(
                task,
                "backend",
                PhaseGuidance.changes("rename it")!!,
                "dev@acme.example",
                requiredAgent = "mac-1",
            )

        val round = rounds.single()
        assertEquals(ExecutionKind.REVIEW_REWORK, round.kind)
        assertEquals("backend", round.repo)
        assertEquals(ExecutionMode.REQUEST_CHANGES, round.mode)
        assertEquals("mac-1", round.requiredAgent)
        val feedback = ReworkModes.decode(mapper, round.payloadFeedback)!!
        assertEquals(FeedbackSource.OPERATOR, feedback.source)
        assertEquals("rename it", feedback.text)
        // Only a round of pull-request comments moves the watermark: this one keeps none.
        assertNull(round.payloadGuidance)
    }

    @Test
    fun `a round of pull-request comments keeps the comments the pull request had, and how many`() {
        val task = task(DeliveryPhase.REVIEW)

        val round =
            externalAgentDispatchService.dispatchReviewRound(
                task,
                "backend",
                "ai/CRUISE-42-x",
                AgentFeedback(source = FeedbackSource.PR_COMMENTS),
                requiredAgent = null,
                commentIds = listOf(3L, 5L, 8L),
            )

        assertEquals(3, ReworkModes.watermarkOf(mapper, round.payloadGuidance))
        assertEquals(listOf(3L, 5L, 8L), ReworkModes.commentIdsOf(mapper, round.payloadGuidance))
    }

    @Test
    fun `a round of review fixes restarts the Review clock on the task as it is now`() {
        val task = task(DeliveryPhase.REVIEW)
        val now =
            asItIsNow(task).apply {
                phaseTimings.add(
                    DeliveryPhaseTiming(taskId = task.id!!, phase = DeliveryPhase.REVIEW, startedAt = Instant.EPOCH, completedAt = Instant.EPOCH),
                )
            }

        externalAgentDispatchService.dispatchReviewRound(
            task,
            "backend",
            "ai/CRUISE-42-x",
            AgentFeedback(source = FeedbackSource.PR_COMMENTS),
            requiredAgent = null,
        )

        val timing = now.phaseTimings.single()
        assertTrue(timing.startedAt!!.isAfter(Instant.EPOCH), "started again: ${timing.startedAt}")
        assertNull(timing.completedAt)
    }

    @Test
    fun `a failed round is queued again, unchanged, and a completed one is not`() {
        val task = task(DeliveryPhase.REVIEW)
        val failed =
            execution(
                task.id,
                state = ExecutionState.FAILED,
                kind = ExecutionKind.REVIEW_REWORK,
                phaseKey = "REVIEW",
                guidance = "{\"totalComments\":2}",
            ).apply { payloadFeedback = ReworkModes.encode(mapper, AgentFeedback(source = FeedbackSource.PR_COMMENTS)) }
        val done = execution(task.id, state = ExecutionState.COMPLETED, kind = ExecutionKind.REVIEW_REWORK, phaseKey = "REVIEW", repo = "web")
        history(task.id!!, failed, done)

        val again = externalAgentDispatchService.retryFailedRounds(task).single()

        assertEquals("backend", again.repo)
        assertEquals("{\"totalComments\":2}", again.payloadGuidance)
        assertEquals(ExecutionState.PENDING, again.state)
    }

    @Test
    fun `open work on a repository is any phase run of the task, or a round on that repository`() {
        val id = UUID.randomUUID()
        open(id, execution(id, state = ExecutionState.PENDING, kind = ExecutionKind.REVIEW_REWORK, phaseKey = "REVIEW", repo = "core"))

        assertTrue(externalAgentDispatchService.hasOpenWorkOn(id, "core"))
        assertFalse(externalAgentDispatchService.hasOpenWorkOn(id, "web"))
    }

    @Test
    fun `an open phase run counts as work on every repository`() {
        val id = UUID.randomUUID()
        open(id, execution(id, state = ExecutionState.CLAIMED))

        assertTrue(externalAgentDispatchService.hasOpenWorkOn(id, "web"))
    }

    @Test
    fun `the head commit of the latest CI round is what the next CI round is measured against`() {
        val id = UUID.randomUUID()
        val ci =
            execution(id, state = ExecutionState.COMPLETED, kind = ExecutionKind.REVIEW_REWORK, phaseKey = "REVIEW", repo = "core")
                .apply { payloadFeedback = ReworkModes.encode(mapper, AgentFeedback(source = FeedbackSource.CI, ciHeadSha = "abc")) }
        history(id, ci)

        assertEquals("abc", externalAgentDispatchService.lastCiRoundHeadSha(id, "core"))
        assertNull(externalAgentDispatchService.lastCiRoundHeadSha(id, "web"))
    }

    @Test
    fun `an IMPLEMENT counts as the agent's when its latest run went outside`() {
        val id = UUID.randomUUID()
        val local =
            PhaseExecution(taskId = id, kind = ExecutionKind.PHASE, issueKey = "CRUISE-42", phaseKey = "IMPLEMENT", state = ExecutionState.COMPLETED)
        `when`(executionRepository.findFirstByTaskIdAndKindAndPhaseKeyOrderByCreatedAtDesc(id, ExecutionKind.PHASE, "IMPLEMENT"))
            .thenReturn(execution(id, state = ExecutionState.COMPLETED))
            .thenReturn(local)

        assertTrue(externalAgentDispatchService.lastImplementWasExternal(id))
        assertFalse(externalAgentDispatchService.lastImplementWasExternal(id))
    }

    @Test
    fun `any phase counts as the agent's when its own latest run went outside`() {
        val id = UUID.randomUUID()
        val local =
            PhaseExecution(taskId = id, kind = ExecutionKind.PHASE, issueKey = "CRUISE-42", phaseKey = "PLAN", state = ExecutionState.COMPLETED)
        `when`(executionRepository.findFirstByTaskIdAndKindAndPhaseKeyOrderByCreatedAtDesc(id, ExecutionKind.PHASE, "PLAN"))
            .thenReturn(execution(id, state = ExecutionState.COMPLETED, phaseKey = "PLAN"))
            .thenReturn(local)
            .thenReturn(null)

        assertTrue(externalAgentDispatchService.lastRunWasExternal(id, DeliveryPhase.PLAN))
        assertFalse(externalAgentDispatchService.lastRunWasExternal(id, DeliveryPhase.PLAN))
        assertFalse(externalAgentDispatchService.lastRunWasExternal(id, DeliveryPhase.PLAN), "a phase that never ran is nobody's yet")
    }

    // ── Abandon, leases, switches ────────────────────────────────────────────────

    @Test
    fun `abandonActive nulls claim tokens and stamps ABANDONED`() {
        val taskId = UUID.randomUUID()
        val active = execution(taskId)
        open(taskId, active)

        externalAgentDispatchService.abandonActive(taskId, "stopped by the operator")

        assertEquals(ExecutionState.ABANDONED, active.state)
        assertNull(active.claimToken)
        assertEquals("stopped by the operator", active.error)
        assertNotNull(active.finishedAt)
        verify(executionRepository, atLeastOnce()).saveAll(ArgumentMatchers.anyIterable())
    }

    @Test
    fun `an expired lease is requeued with its request, its mode and the agent it was pinned to`() {
        val taskId = UUID.randomUUID()
        val dead =
            execution(taskId, attempt = 2, guidance = "fix the review comments").apply {
                requiredAgent = "mac-1"
                mode = ExecutionMode.FULL_REWORK
                payloadFeedback = "{\"source\":\"OPERATOR\"}"
            }
        expired(dead)

        externalAgentDispatchService.sweepExpiredLeases()

        // Abandoned by one statement guarded by the lease it found expired, not by a save of the copy it read.
        verify(executionRepository).abandonExpiredLease(eqTo(dead.id!!), eqTo("lease expired without a result"), anyOfType(Instant::class.java))
        assertEquals(ExecutionState.ABANDONED, dead.state)
        assertNull(dead.claimToken)
        val captor = ArgumentCaptor.forClass(PhaseExecution::class.java)
        verify(executionRepository, times(1)).save(captor.capture())
        val fresh = captor.value
        assertEquals(ExecutionState.PENDING, fresh.state)
        assertEquals(3, fresh.attempt)
        assertEquals(1, fresh.leaseExpiries)
        assertEquals("fix the review comments", fresh.payloadGuidance)
        assertEquals(ExecutionMode.FULL_REWORK, fresh.mode)
        assertEquals("{\"source\":\"OPERATOR\"}", fresh.payloadFeedback)
        assertEquals("mac-1", fresh.requiredAgent)
        assertNull(fresh.claimToken)
    }

    /**
     * An agent that takes a run and lets its lease lapse again and again is not handed it forever: at the project's limit of
     * expiries in a row the run is not queued again, and its phase is stopped with the reason and what to do in the log.
     */
    @Test
    fun `at the limit of expired leases in a row the run is not queued again and its phase is stopped, saying why`() {
        val t = task().apply { phaseStatus = PhaseStatus.RUNNING }
        // The seventh run of the phase, its third lease in a row to lapse: the count is the run's own, not its attempt.
        val dead = execution(t.id, attempt = 7, leaseExpiries = 2)
        expired(dead)

        externalAgentDispatchService.sweepExpiredLeases()

        assertEquals(ExecutionState.ABANDONED, dead.state)
        verify(executionRepository).abandonExpiredLease(eqTo(dead.id!!), eqTo("lease expired without a result"), anyOfType(Instant::class.java))
        verify(executionRepository, never()).save(anyOfType(PhaseExecution::class.java))
        assertEquals(PhaseStatus.FAILED, stored[t.id!!]!!.phaseStatus)
        assertTrue(taskLog.textAppendedTo(t).contains("3 times in a row"), taskLog.textAppendedTo(t))
    }

    @Test
    fun `the limit of expired leases in a row is the project's to set`() {
        `when`(settings.getInt(DeliverySettingKeys.EXTERNAL_LEASE_EXPIRY_LIMIT, 3)).thenReturn(5)
        val t = task().apply { phaseStatus = PhaseStatus.RUNNING }
        expired(execution(t.id, attempt = 3, leaseExpiries = 2))

        externalAgentDispatchService.sweepExpiredLeases()

        val captor = ArgumentCaptor.forClass(PhaseExecution::class.java)
        verify(executionRepository, times(1)).save(captor.capture())
        assertEquals(4, captor.value.attempt)
        assertEquals(3, captor.value.leaseExpiries)
        assertEquals(PhaseStatus.RUNNING, stored[t.id!!]!!.phaseStatus)
    }

    /** A phase that moved on, or no longer runs, is left as it is: the run is only not queued again. */
    @Test
    fun `at the limit a phase that moved on is left as it is`() {
        val t = task(DeliveryPhase.REVIEW).apply { phaseStatus = PhaseStatus.WAITING_APPROVAL }
        expired(execution(t.id, leaseExpiries = 2))

        externalAgentDispatchService.sweepExpiredLeases()

        verify(executionRepository, never()).save(anyOfType(PhaseExecution::class.java))
        assertEquals(PhaseStatus.WAITING_APPROVAL, stored[t.id!!]!!.phaseStatus)
    }

    /**
     * A heartbeat moved the lease on, or a result ended the run, after the sweep read it expired: the guarded abandon
     * changes nothing ([PhaseExecutionRepository.abandonExpiredLease] answers 0), so the run is the agent's still and
     * nothing is queued again — and a run at the limit stops no phase.
     */
    @Test
    fun `a run renewed or ended after the sweep read it is neither abandoned, nor queued again, nor stops its phase`() {
        val t = task().apply { phaseStatus = PhaseStatus.RUNNING }
        val renewed = execution(t.id, leaseExpiries = 0)
        val atTheLimit = execution(t.id, repo = "web", leaseExpiries = 2)
        expired(renewed, atTheLimit)
        `when`(executionRepository.abandonExpiredLease(anyOfType(UUID::class.java), anyString(), anyOfType(Instant::class.java))).thenReturn(0)

        externalAgentDispatchService.sweepExpiredLeases()

        verify(executionRepository, never()).save(anyOfType(PhaseExecution::class.java))
        assertEquals(ExecutionState.CLAIMED, renewed.state)
        assertEquals("claim-token", renewed.claimToken)
        assertEquals(PhaseStatus.RUNNING, stored[t.id!!]!!.phaseStatus)
        assertFalse(taskLog.textAppendedTo(t).contains("in a row"), taskLog.textAppendedTo(t))
    }

    /** [runs] are what the sweep reads as expired, each with an id as a run read from the database has. */
    private fun expired(vararg runs: PhaseExecution) =
        `when`(
            executionRepository.findByStateAndWorkerIdAndLeaseExpiresAtBefore(
                anyOfType(ExecutionState::class.java),
                anyString(),
                anyOfType(Instant::class.java),
            ),
        ).thenReturn(runs.map(::withRunId))

    private fun withRunId(run: PhaseExecution): PhaseExecution {
        val idField = BaseEntity::class.java.getDeclaredField("id")
        idField.isAccessible = true
        if (idField.get(run) == null) idField.set(run, UUID.randomUUID())
        return run
    }

    /** A hand-over an agent let go is the hand-over's to give up on — done locally, not queued again. */
    @Test
    fun `an expired QA hand-over is not requeued by the lease sweep`() {
        val handover = execution(UUID.randomUUID(), kind = ExecutionKind.QA_HANDOVER, phaseKey = "REVIEW")
        expired(handover)

        externalAgentDispatchService.sweepExpiredLeases()

        assertEquals(ExecutionState.CLAIMED, handover.state)
        verify(executionRepository, never()).abandonExpiredLease(anyOfType(UUID::class.java), anyString(), anyOfType(Instant::class.java))
        verify(executionRepository, never()).save(anyOfType(PhaseExecution::class.java))
    }

    @Test
    fun `a QA hand-over is queued for the agent it is pinned to, on the primary repository`() {
        val t = task(DeliveryPhase.REVIEW)
        `when`(executionRepository.save(anyOfType(PhaseExecution::class.java))).thenAnswer { it.arguments[0] }

        val queued = externalAgentDispatchService.dispatchHandover(t, "mac-1")

        assertEquals(ExecutionKind.QA_HANDOVER, queued.kind)
        assertEquals(ExecutionState.PENDING, queued.state)
        assertEquals("mac-1", queued.requiredAgent)
        assertEquals("REVIEW", queued.phaseKey)
        assertEquals(ExecutionMode.INITIAL, queued.mode)
    }

    @Test
    fun `hasActiveExternal reflects whether a pending or claimed execution exists`() {
        val taskId = UUID.randomUUID()
        `when`(
            executionRepository.findByTaskIdAndWorkerIdAndStateIn(
                taskId,
                EXTERNAL_WORKER_ID,
                listOf(ExecutionState.PENDING, ExecutionState.CLAIMED),
            ),
        ).thenReturn(listOf(execution(taskId)))
            .thenReturn(emptyList())

        assertTrue(externalAgentDispatchService.hasActiveExternal(taskId))
        assertFalse(externalAgentDispatchService.hasActiveExternal(taskId))
    }
}
