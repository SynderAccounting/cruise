package com.synder.cruise.delivery.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.docs.DocumentStorageTargets
import com.synder.cruise.delivery.docs.PhaseDocumentStore
import com.synder.cruise.delivery.docs.PhaseDocumentWorkspace
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.engine.EngineId
import com.synder.cruise.delivery.execution.ExecutionSpec
import com.synder.cruise.delivery.execution.PhaseExecutor
import com.synder.cruise.delivery.external.service.ExecutorChoice
import com.synder.cruise.delivery.external.service.ExternalAgentDispatchService
import com.synder.cruise.delivery.external.service.PhaseExecutorPolicyService
import com.synder.cruise.delivery.prompts.PromptKey
import com.synder.cruise.delivery.prompts.PromptSource
import com.synder.cruise.delivery.prompts.PromptTemplate
import com.synder.cruise.delivery.prompts.PromptTemplateCatalog
import com.synder.cruise.delivery.prompts.PromptTemplates
import com.synder.cruise.delivery.prompts.TemplateUse
import com.synder.cruise.delivery.prompts.service.PromptTemplateSource
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixPrRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixRepository
import com.synder.cruise.delivery.repository.DeliveryRepoTargetRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.skills.domain.MappedSkill
import com.synder.cruise.skills.domain.RunSkills
import com.synder.cruise.skills.domain.SkillMode
import com.synder.cruise.skills.domain.SkillStatus
import com.synder.cruise.skills.service.ProjectMappedSkills
import com.synder.cruise.sources.canonicalSourceSettings
import com.synder.cruise.sources.collector.domain.SnapshotStatus
import com.synder.cruise.sources.collector.service.PhaseSnapshot
import com.synder.cruise.sources.collector.service.PhaseSources
import com.synder.cruise.sources.collector.service.SnapshotReadingService
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.Collections
import java.util.Optional
import java.util.UUID
import java.util.concurrent.RejectedExecutionException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentMatchers
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder

@Suppress("UNCHECKED_CAST")
private fun <T> anyType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

private fun anyCallback(): ((UUID, Boolean) -> Unit)? = ArgumentMatchers.any()

private fun anyUuid(): UUID = ArgumentMatchers.any(UUID::class.java) ?: UUID(0, 0)

/**
 * A local phase start, answered first and prepared afterwards.
 *
 * Start, Retry & continue and Request Changes used to read Jira, fetch and add a worktree for every repository, stage the
 * documents and only then launch — all on the request, which the proxy gave up on after a minute. Now the request takes
 * the task's place and a session slot, writes what the start writes and answers RUNNING, "preparing since"; a worker
 * prepares and launches afterwards ([HeldStarts] keeps it waiting until a test runs it), and launches only into a task
 * that still wants it.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DeliveryServiceAsyncStartTest {
    @Mock lateinit var repository: DeliveryTaskRepository

    private val taskLog by lazy { taskLogSpy(repository) }

    @Mock lateinit var jiraClient: JiraClient

    @Mock lateinit var agentSessionManager: AgentSessionManager

    @Mock lateinit var phaseExecutor: PhaseExecutor

    @Mock lateinit var gitHubClient: GitHubClient

    @Mock lateinit var deliveryLifecycleService: DeliveryLifecycleService

    @Mock lateinit var settings: DeliverySettingsResolver

    @Mock lateinit var phasesResolver: DeliveryPhasesResolver

    @Mock lateinit var workspaceManager: SessionWorkspaceManager

    @Mock lateinit var repoTargetRepository: DeliveryRepoTargetRepository

    @Mock lateinit var qaDeployService: QaDeployService

    @Mock lateinit var externalAgentDispatchService: ExternalAgentDispatchService

    @TempDir lateinit var reposDir: File

    private val transactions = RecordedTransactions()

    private val held = HeldStarts()

    /** Whether the branch is a storage target — what decides if a start excludes the task's documents directory. */
    private val storageTargets = Mockito.mock(DocumentStorageTargets::class.java)

    private lateinit var starts: PhaseStarts

    /** The local-session gate: a mock refuses nothing until a test says otherwise. */
    private val localSessions = Mockito.mock(LocalSessionPolicy::class.java)

    private lateinit var deliveryService: DeliveryService

    /** Every session launched, in order, and the task's start marker at the moment it was. */
    private val launched = mutableListOf<ExecutionSpec>()
    private val markerAtLaunch = mutableListOf<Instant?>()

    /** Whether the session manager starts what it is asked to. */
    private var launches = true

    /** What [DeliveryTaskRepository.findById] answers: the task as it is "now". A test swaps it to stand for somebody's write. */
    private var current: DeliveryTask? = null

    @BeforeEach
    fun setUp() {
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(reposDir.absolutePath)
        `when`(settings.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("backend")
        `when`(settings.getString(DeliverySettingKeys.BASE_BRANCH, "")).thenReturn("main")
        `when`(settings.getString(DeliverySettingKeys.REVIEWERS_FRONTEND, "")).thenReturn("")
        `when`(settings.getString(DeliverySettingKeys.PR_TITLE_FORMAT, "{issueKey} [AI]: {description}"))
            .thenReturn("{issueKey} [AI]: {description}")
        `when`(repository.findById(anyUuid())).thenAnswer { Optional.ofNullable(current) }
        `when`(repository.save(anyType(DeliveryTask::class.java))).thenAnswer { it.arguments[0] }
        `when`(workspaceManager.prepare(ArgumentMatchers.anyString(), ArgumentMatchers.anyString(), anyType(WorkspaceSpec::class.java)))
            .thenAnswer { ".worktrees/${it.arguments[0] as String}" }
        `when`(jiraClient.getIssue(ArgumentMatchers.anyString())).thenThrow(RuntimeException("offline"))
        `when`(agentSessionManager.engineIdFor(anyUuid(), ArgumentMatchers.anyString())).thenReturn(EngineId.CLAUDE.id)
        `when`(phaseExecutor.startForTask(anyType(ExecutionSpec::class.java), anyCallback())).thenAnswer { inv ->
            if (!launches) return@thenAnswer false
            launched += inv.arguments[0] as ExecutionSpec
            markerAtLaunch += current?.startRequestedAt
            true
        }
        SecurityContextHolder.getContext().authentication = UsernamePasswordAuthenticationToken("kate@acme.example", "x", emptyList())
        starts = heldStarts(agentSessionManager, held)
        deliveryService = deliveryService()
    }

    /** The service under test; [snapshotReading] decides whether a phase reads its task's snapshot (null: the excerpt). */
    private fun deliveryService(
        snapshotReading: SnapshotReadingService? = null,
        promptTemplates: PromptTemplateSource? = null,
        mappedSkills: ProjectMappedSkills? = null,
    ) = DeliveryService(
        repository,
        jiraClient,
        agentSessionManager,
        gitHubClient,
        deliveryLifecycleService,
        settings,
        phasesResolver,
        workspaceManager,
        Mockito.mock(PhaseDocumentWorkspace::class.java),
        repoTargetRepository,
        RepoTargetTeardownService(gitHubClient, workspaceManager, GitExecutor(), settings),
        noPersonalTokens(),
        troubleRecorder(taskLog = taskLog),
        qaDeployService,
        JiraPhaseContextReader(jiraClient, JiraImageStore(jiraClient, settings), noFigma(), settings, canonicalSourceSettings()),
        Mockito.mock(ReviewHandoffService::class.java),
        Mockito.mock(DeliveryBugFixRepository::class.java),
        Mockito.mock(DeliveryBugFixPrRepository::class.java),
        phaseExecutor,
        externalAgentDispatchService,
        // A real policy over fresh mocks reads as "local", unless a task assigns a phase to an agent itself.
        PhaseExecutorPolicyService(
            Mockito.mock(DeliverySettingsResolver::class.java),
            Mockito.mock(DeliveryAgentRepository::class.java),
        ),
        Mockito.mock(PhaseExecutionRepository::class.java),
        Mockito.mock(PhaseDocumentStore::class.java),
        storageTargets,
        PhaseTimeline(taskWriter(repository), taskLog),
        taskLog,
        taskWriter(repository, transactions),
        starts,
        Mockito.mock(JiraHandoverService::class.java),
        snapshotReading,
        localSessions = localSessions,
        promptTemplates = promptTemplates,
        mappedSkills = mappedSkills,
    )

    @AfterEach
    fun tearDown() {
        SecurityContextHolder.clearContext()
        AuditNote.take()
    }

    /** ACME-60 in [phase] and [status], on [repos] (all cloned); it is what the repository answers until a test swaps it. */
    private fun task(
        status: PhaseStatus,
        vararg repos: String,
        phase: DeliveryPhase = DeliveryPhase.IMPLEMENT,
    ): DeliveryTask {
        val t = copyOf(status, phase, repos.toList())
        t.logOutput = "--- the previous run ---\n"
        repos.forEach { File(reposDir, "$it/.git").mkdirs() }
        current = t
        return t
    }

    private fun copyOf(
        status: PhaseStatus,
        phase: DeliveryPhase,
        repos: List<String>,
        id: UUID = UUID.randomUUID(),
    ): DeliveryTask {
        val t =
            DeliveryTask(
                issueKey = "ACME-60",
                summary = "Fix the thing",
                phases = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT",
                phase = phase,
                phaseStatus = status,
            )
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(t, id)
        repos.forEach { t.repoTargets.add(DeliveryRepoTarget(taskId = id, repo = it, branch = "ACME-60-AI-fix")) }
        return t
    }

    /** A refused start wrote nothing: no transaction, no log statement, no save — and the task is as it was. */
    private fun nothingWritten(
        t: DeliveryTask,
        status: PhaseStatus,
    ) {
        assertThat(transactions.events).isEmpty()
        assertThat(taskLog.appendedTo(t)).isEmpty()
        assertThat(taskLog.replacementsOf(t)).isEmpty()
        assertThat(taskLog.touchesOf(t)).isEmpty()
        verify(repository, never()).save(anyType(DeliveryTask::class.java))
        assertThat(t.phaseStatus).isEqualTo(status)
        assertThat(t.startRequestedAt).isNull()
    }

    // ── Accepting ───────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a start of a task whose start is being prepared is refused, with nothing written`() {
        val t = task(PhaseStatus.PENDING, "backend")
        starts.begin(t.id!!, t.issueKey)

        assertThatThrownBy { deliveryService.startPhase(t.id!!) }
            .isInstanceOf(StartAlreadyBeingPrepared::class.java)
            .hasMessage("A start is already being prepared for ACME-60.")
        nothingWritten(t, PhaseStatus.PENDING)
    }

    @Test
    fun `a start with no free session slot is refused, with nothing written and nothing held`() {
        val t = task(PhaseStatus.PENDING, "backend")
        `when`(agentSessionManager.reserveSlot(t.id!!)).thenThrow(NoFreeSessionSlot(2))

        assertThatThrownBy { deliveryService.startPhase(t.id!!) }
            .isInstanceOf(NoFreeSessionSlot::class.java)
            .hasMessage("No free session slot: all 2 session slots of the server are in use.")
        nothingWritten(t, PhaseStatus.PENDING)
        assertThat(starts.isPreparing(t.id!!)).isFalse()
    }

    /** The local-session gate: a project whose work does not run here takes no place, no slot and writes nothing. */
    @Test
    fun `a start the local-session gate refuses is refused with its reason, with nothing written and no slot taken`() {
        val t = task(PhaseStatus.PENDING, "backend")
        doThrow(LocalSessionRefused(REFUSED)).`when`(localSessions).checkAgent(true)

        assertThatThrownBy { deliveryService.startPhase(t.id!!) }.isInstanceOf(LocalSessionRefused::class.java).hasMessage(REFUSED)

        nothingWritten(t, PhaseStatus.PENDING)
        verify(agentSessionManager, never()).reserveSlot(anyUuid())
        assertThat(starts.isPreparing(t.id!!)).isFalse()
    }

    /** What the queue asks before it takes a task: the gate's answer for a phase that would run here, none for an agent's. */
    @Test
    fun `the queue hears the gate's refusal of a local phase, and none for a phase an external agent runs`() {
        val local = task(PhaseStatus.PENDING, "backend")
        `when`(localSessions.agentRefusal(true)).thenReturn(REFUSED)

        assertThat(deliveryService.localStartRefusal(local)).isEqualTo(REFUSED)
        assertThat(deliveryService.localStartRefusal(local.apply { phaseExecutors = "IMPLEMENT=external" })).isNull()
    }

    /**
     * A gate failure (a bad Claude token's decryption, say) must not 500 the card: `queueHold` is null, the same as
     * "nothing holds it", never a thrown exception reaching the response.
     */
    @Test
    fun `a queued task whose gate call fails answers with no queueHold, not an exception`() {
        val t = task(PhaseStatus.PENDING, "backend").apply { queued = true }.apply { queuedAt = Instant.now() }
        `when`(localSessions.agentRefusal(true)).thenThrow(RuntimeException("could not decrypt the Claude token"))

        val response = deliveryService.getById(t.id!!)

        assertThat(response.queueHold).isNull()
    }

    /**
     * What a person's Enqueue asks: the gate's answer for a reason waiting never ends — asked without the
     * Claude subscription, which the queue waits for — and none for a phase an external agent runs.
     */
    @Test
    fun `Enqueue hears the gate's refusal that waiting never ends, not a Claude subscription the queue waits for`() {
        val local = task(PhaseStatus.PENDING, "backend")
        `when`(localSessions.refusal(true)).thenReturn("Claude's usage limit was reached")
        assertThat(deliveryService.enqueueRefusal(local)).isNull()

        `when`(localSessions.refusal(false)).thenReturn(REFUSED)
        assertThat(deliveryService.enqueueRefusal(local)).isEqualTo(REFUSED)
        assertThat(deliveryService.enqueueRefusal(local.apply { phaseExecutors = "IMPLEMENT=external" })).isNull()
    }

    /** Retry & continue has no status guard of its own: this is what keeps it from preparing the same task twice. */
    @Test
    fun `Retry and continue is refused while a start of the task is being prepared, and kills nothing`() {
        val t = task(PhaseStatus.RUNNING, "backend")
        starts.begin(t.id!!, t.issueKey)

        assertThatThrownBy { deliveryService.continuePhase(t.id!!) }.isInstanceOf(StartAlreadyBeingPrepared::class.java)
        nothingWritten(t, PhaseStatus.RUNNING)
        verify(agentSessionManager, never()).abortSession(t.id!!)
    }

    @Test
    fun `Retry and continue with no free session slot is refused, with nothing written`() {
        val t = task(PhaseStatus.FAILED, "backend")
        `when`(agentSessionManager.reserveSlot(t.id!!)).thenThrow(NoFreeSessionSlot(2))

        assertThatThrownBy {
            deliveryService.retryAndContinue(
                t.id!!,
            )
        }.hasMessage("No free session slot: all 2 session slots of the server are in use.")
        nothingWritten(t, PhaseStatus.FAILED)
    }

    @Test
    fun `an accepted start answers at once - RUNNING, preparing since now, the log saying what is being prepared`() {
        val t = task(PhaseStatus.PENDING, "backend", "listener").apply { queued = true }.apply { queuedAt = Instant.now() }

        val response = deliveryService.startPhase(t.id!!)

        assertThat(response.phaseStatus).isEqualTo(PhaseStatus.RUNNING)
        assertThat(response.preparingSince).isNotNull()
        assertThat(t.startRequestedAt).isEqualTo(response.preparingSince)
        assertThat(t.queued).describedAs("a started task is out of the auto-start queue").isFalse()
        assertThat(taskLog.replacementsOf(t)).describedAs("a fresh start's blank page").containsExactly(null)
        assertThat(taskLog.textAppendedTo(t)).contains("--- preparing: backend, listener ---")
        assertThat(taskLog.touchesOf(t)).containsExactly(response.preparingSince)
        assertThat(transactions.events).describedAs("one write, through the task writer").containsExactly("begin", "commit")
        verify(repository, never()).save(anyType(DeliveryTask::class.java))
        assertThat(launched).describedAs("nothing is prepared on the request").isEmpty()
        verify(workspaceManager, never()).prepare(ArgumentMatchers.anyString(), ArgumentMatchers.anyString(), anyType(WorkspaceSpec::class.java))
        assertThat(held.waiting).isEqualTo(1)
        assertThat(starts.isPreparing(t.id!!)).isTrue()
    }

    @Test
    fun `Retry and continue answers at once too - the hung session killed once the slot is held, the log kept`() {
        val t = task(PhaseStatus.RUNNING, "backend")
        `when`(agentSessionManager.isSessionActive(t.id!!)).thenReturn(true)

        val response = deliveryService.continuePhase(t.id!!)

        val order = inOrder(agentSessionManager)
        order.verify(agentSessionManager).reserveSlot(t.id!!)
        order.verify(agentSessionManager).abortSession(t.id!!)
        assertThat(response.preparingSince).isNotNull()
        assertThat(taskLog.replacementsOf(t)).describedAs("Retry & continue keeps the log").isEmpty()
        assertThat(taskLog.textAppendedTo(t)).contains("\n--- RETRY & CONTINUE ---\n", "--- preparing: backend ---")
        assertThat(launched).isEmpty()
    }

    /** The worker has no security context: who asked for the changes is read while the request is answered. */
    @Test
    fun `Request Changes records who asked while the request is answered, and the session gets the request`() {
        val t = task(PhaseStatus.WAITING_APPROVAL, "backend")

        deliveryService.requestChanges(t.id!!, "rename the column", null)
        SecurityContextHolder.clearContext()
        held.run()

        assertThat(t.feedbackHistory.single().author).isEqualTo("kate@acme.example")
        assertThat(taskLog.textAppendedTo(t)).contains("\n--- REQUEST CHANGES ---\nrename the column\n---\n")
        assertThat(launched.single().prompt).contains("rename the column")
    }

    /** The approval stands whatever happens to the start that follows it — so a refused start has to say so on the task. */
    @Test
    fun `Approve and Run Next with no free session slot leaves the next phase waiting, and the log says why`() {
        val t = task(PhaseStatus.WAITING_APPROVAL, "backend", phase = DeliveryPhase.PLAN)
        t.phases = "PLAN,IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT"
        `when`(agentSessionManager.reserveSlot(t.id!!)).thenThrow(NoFreeSessionSlot(2))

        val response = deliveryService.advancePhase(t.id!!, autoStart = true)

        assertThat(response.phase).isEqualTo(DeliveryPhase.IMPLEMENT)
        assertThat(response.phaseStatus).isEqualTo(PhaseStatus.PENDING)
        assertThat(
            taskLog.textAppendedTo(t),
        ).contains("\n--- IMPLEMENT was not started: No free session slot: all 2 session slots of the server are in use. ---\n")
    }

    @Test
    fun `a phase an external agent runs is still handed over on the caller's thread, with no slot reserved`() {
        val t = task(PhaseStatus.PENDING, "backend").apply { phaseExecutors = "IMPLEMENT=external" }
        `when`(
            externalAgentDispatchService.requeuePhase(
                anyType(DeliveryTask::class.java),
                ArgumentMatchers.anyString(),
                anyType(ExternalAgentDispatchService.PhaseRequest::class.java),
            ),
        ).thenReturn(
            PhaseExecution(taskId = t.id, kind = ExecutionKind.PHASE, issueKey = "ACME-60", phaseKey = "IMPLEMENT", state = ExecutionState.PENDING),
        )

        val response = deliveryService.startPhase(t.id!!)

        assertThat(response.preparingSince).isNull()
        assertThat(taskLog.textAppendedTo(t)).contains("--- waiting for the external agent ---")
        verify(agentSessionManager, never()).reserveSlot(anyUuid())
        assertThat(held.waiting).isZero()
    }

    // ── Preparing and launching ─────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `the prepared start launches its session in the slot it reserved, its marker cleared first`() {
        val t = task(PhaseStatus.PENDING, "backend")
        deliveryService.startPhase(t.id!!)

        held.run()

        val spec = launched.single()
        assertThat(spec.reserved).isTrue()
        assertThat(spec.workingDir).isEqualTo(".worktrees/backend")
        assertThat(markerAtLaunch.single()).describedAs("the marker is cleared before the session starts").isNull()
        assertThat(t.startRequestedAt).isNull()
        assertThat(taskLog.textAppendedTo(t)).contains("SESSION START: backend")
        assertThat(starts.isPreparing(t.id!!)).isFalse()
    }

    /** The project's templates make the prompt, and the run is told which: the phase's own and the project's rules. */
    @Test
    fun `the prompt is rendered with the project's templates, and the run carries which`() {
        val ours = PromptTemplateCatalog.builtin(PromptKey.IMPLEMENT).replace("You are a Cruise Developer", "You are Acme's implementer")
        val asked = mutableListOf<UUID?>()
        deliveryService =
            deliveryService(
                promptTemplates = { projectId ->
                    asked += projectId
                    PromptTemplates.BUILT_IN.withDraft(PromptKey.IMPLEMENT, ours, PromptSource.PROJECT)
                },
            )
        val t = task(PhaseStatus.PENDING, "backend")
        deliveryService.startPhase(t.id!!)

        held.run()

        val spec = launched.single()
        assertThat(spec.prompt.trimStart()).startsWith("You are Acme's implementer performing the IMPLEMENT phase for Jira issue ACME-60")
        assertThat(spec.prompt).contains("PROJECT BUILD & TEST RULES (MANDATORY)")
        assertThat(spec.promptTemplates).isEqualTo(
            mapOf("IMPLEMENT" to TemplateUse(PromptSource.PROJECT, null), "PROJECT_RULES" to TemplateUse(PromptSource.BUILTIN, null)),
        )
        assertThat(asked).containsExactly(t.projectId)
    }

    /** A task keeps its templates — the start renders the ones it keeps, and the run carries which. */
    @Test
    fun `the prompt is rendered with the templates the task keeps, not the project's now`() {
        val kept = PromptTemplateCatalog.builtin(PromptKey.IMPLEMENT).replace("You are a Cruise Developer", "You are the kept implementer")
        val now = PromptTemplateCatalog.builtin(PromptKey.IMPLEMENT).replace("You are a Cruise Developer", "You are the newer implementer")
        deliveryService =
            deliveryService(
                promptTemplates =
                    object : PromptTemplateSource {
                        override fun forProject(projectId: UUID?) = PromptTemplates.BUILT_IN.withDraft(PromptKey.IMPLEMENT, now, PromptSource.PROJECT)

                        override fun forTask(task: DeliveryTask) =
                            PromptTemplates(
                                PromptKey.entries.map {
                                    if (it == PromptKey.IMPLEMENT) PromptTemplate(it, kept, PromptSource.PROJECT, 4) else PromptTemplates.BUILT_IN[it]
                                },
                            )
                    },
            )
        val t = task(PhaseStatus.PENDING, "backend")
        deliveryService.startPhase(t.id!!)

        held.run()

        val spec = launched.single()
        assertThat(spec.prompt.trimStart()).startsWith("You are the kept implementer performing the IMPLEMENT phase for Jira issue ACME-60")
        assertThat(spec.promptTemplates).isEqualTo(
            mapOf("IMPLEMENT" to TemplateUse(PromptSource.PROJECT, 4), "PROJECT_RULES" to TemplateUse(PromptSource.BUILTIN, null)),
        )
    }

    @Test
    fun `a start with the branch off the storage targets excludes the task's documents in its repository`() {
        `when`(storageTargets.git()).thenReturn(false)
        val t = task(PhaseStatus.PENDING, "backend")
        deliveryService.startPhase(t.id!!)

        held.run()

        verify(workspaceManager).excludeDocuments("backend", "ACME-60", true)
    }

    /** An exclusion left from a GitHub-off setting would make every `git add` of the phase's document fail. */
    @Test
    fun `a start with the branch a storage target lifts an exclusion left from before`() {
        `when`(storageTargets.git()).thenReturn(true)
        val t = task(PhaseStatus.PENDING, "backend")
        deliveryService.startPhase(t.id!!)

        held.run()

        verify(workspaceManager).excludeDocuments("backend", "ACME-60", false)
    }

    /** Read once per start: Settings changed while the start was prepared must not leave the prompt and the clone disagreeing. */
    @Test
    fun `a start's prompt and its exclusion agree even when the setting changes in between`() {
        `when`(storageTargets.git()).thenReturn(true, false)
        val t = task(PhaseStatus.PENDING, "backend")
        deliveryService.startPhase(t.id!!)

        held.run()

        assertThat(launched.single().prompt).contains("- commit it locally,")
        verify(workspaceManager).excludeDocuments("backend", "ACME-60", false)
    }

    /** [SnapshotReadingService] answering every phase start with [sources]. */
    private fun reading(sources: PhaseSources?): SnapshotReadingService =
        Mockito.mock(SnapshotReadingService::class.java) { call ->
            when (call.method.name) {
                "forPhase" -> sources
                "reads" -> sources?.snapshot != null
                else -> null
            }
        }

    /** The excerpt is read live even when the phase also reads a snapshot — a reply in Jira since the snapshot is never missed. */
    @Test
    fun `a phase reading the snapshot is pointed at its folder, and reads the excerpt too`() {
        val dir = reposDir.toPath().resolve(".sources/ACME-60/snap-2").toAbsolutePath()
        val snapshot = PhaseSnapshot(2, SnapshotStatus.READY, dir, Instant.parse("2026-10-18T09:00:00Z"), null)
        deliveryService =
            deliveryService(reading(PhaseSources(snapshot, "this phase reads snapshot 2 of ACME-60 (READY, collected 2026-10-18 09:00 UTC)")))
        val t = task(PhaseStatus.PENDING, "backend")
        deliveryService.startPhase(t.id!!)

        held.run()

        val spec = launched.single()
        assertThat(spec.readDirs).containsExactly(dir.toString())
        assertThat(spec.prompt).contains(
            "TASK SOURCES — beyond the excerpt above, everything the portal collected about ACME-60, in snapshot 2",
            "$dir/ticket.md",
            "WHAT THE PORTAL READ FROM JIRA",
        )
        assertThat(taskLog.textAppendedTo(t)).contains("Sources — this phase reads snapshot 2 of ACME-60 (READY, collected 2026-10-18 09:00 UTC)\n")
        verify(jiraClient).getIssue("ACME-60")
    }

    @Test
    fun `a phase left without a snapshot reads the excerpt, and the log says why`() {
        deliveryService =
            deliveryService(reading(PhaseSources(null, "snapshot 1 of ACME-60 was not ready in 300 s: this phase reads the Jira excerpt")))
        val t = task(PhaseStatus.PENDING, "backend")
        deliveryService.startPhase(t.id!!)

        held.run()

        val spec = launched.single()
        assertThat(spec.readDirs).isEmpty()
        assertThat(spec.prompt).doesNotContain("TASK SOURCES")
        assertThat(taskLog.textAppendedTo(t))
            .contains("Sources — snapshot 1 of ACME-60 was not ready in 300 s: this phase reads the Jira excerpt\nJira — ")
        verify(jiraClient).getIssue("ACME-60")
    }

    /** Somebody wrote the task while its start was prepared: the worker writes only what it decided, onto that task. */
    @Test
    fun `the worker reloads the task and writes what the start hooks decided onto the task as it is then`() {
        val t = task(PhaseStatus.PENDING, "backend")
        deliveryService.startPhase(t.id!!)
        val worked =
            copyOf(
                PhaseStatus.RUNNING,
                DeliveryPhase.IMPLEMENT,
                listOf("backend"),
                id = t.id!!,
            ).apply { startRequestedAt = t.startRequestedAt }
        val fresh =
            copyOf(
                PhaseStatus.RUNNING,
                DeliveryPhase.IMPLEMENT,
                listOf("backend"),
                id = t.id!!,
            ).apply { startRequestedAt = t.startRequestedAt }
        fresh.autopilot = true
        current = worked
        doAnswer { inv ->
            (inv.arguments[0] as DeliveryTask).jiraStatus = "In Progress"
            // Written by somebody else while the hooks talked to Jira.
            current = fresh
            null
        }.`when`(deliveryLifecycleService).onPhaseStart(anyType(DeliveryTask::class.java), anyType(DeliveryRepoTarget::class.java))

        held.run()

        assertThat(fresh.jiraStatus).isEqualTo("In Progress")
        assertThat(fresh.autopilot).isTrue()
        assertThat(fresh.startRequestedAt).isNull()
        assertThat(launched).hasSize(1)
        verify(repository, never()).save(anyType(DeliveryTask::class.java))
    }

    @Test
    fun `a start cancelled while it was being prepared launches nothing and says why`() {
        val t = task(PhaseStatus.PENDING, "backend")
        deliveryService.startPhase(t.id!!)
        starts.cancel(t.id!!, "stopped by kate@acme.example")

        held.run()

        assertThat(launched).isEmpty()
        verify(workspaceManager, never()).prepare(ArgumentMatchers.anyString(), ArgumentMatchers.anyString(), anyType(WorkspaceSpec::class.java))
        assertThat(taskLog.textAppendedTo(t)).contains("\n--- start abandoned: stopped by kate@acme.example ---\n")
        assertThat(t.startRequestedAt).isNull()
        assertThat(starts.isPreparing(t.id!!)).isFalse()
    }

    @Test
    fun `a task deleted while its start was being prepared gets nothing launched and nothing written`() {
        val t = task(PhaseStatus.PENDING, "backend")
        deliveryService.startPhase(t.id!!)
        val linesBefore = taskLog.appendedTo(t).size
        current = null

        held.run()

        assertThat(launched).isEmpty()
        verify(workspaceManager, never()).prepare(ArgumentMatchers.anyString(), ArgumentMatchers.anyString(), anyType(WorkspaceSpec::class.java))
        assertThat(taskLog.appendedTo(t)).hasSize(linesBefore)
        assertThat(starts.isPreparing(t.id!!)).isFalse()
    }

    @Test
    fun `a task that is no longer RUNNING when its start is ready is not launched, and keeps what it is`() {
        val t = task(PhaseStatus.PENDING, "backend")
        deliveryService.startPhase(t.id!!)
        t.phaseStatus = PhaseStatus.FAILED

        held.run()

        assertThat(launched).isEmpty()
        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.FAILED)
        assertThat(t.startRequestedAt).isNull()
        assertThat(taskLog.textAppendedTo(t)).contains("\n--- start abandoned: the task is FAILED now ---\n")
    }

    @Test
    fun `a task that moved on to another phase when its start is ready is not launched`() {
        val t = task(PhaseStatus.PENDING, "backend")
        deliveryService.startPhase(t.id!!)
        t.phase = DeliveryPhase.REVIEW
        t.phaseStatus = PhaseStatus.WAITING_APPROVAL

        held.run()

        assertThat(launched).isEmpty()
        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        assertThat(taskLog.textAppendedTo(t)).contains("\n--- start abandoned: the task moved on to REVIEW ---\n")
    }

    @Test
    fun `a preparation that fails leaves the phase FAILED with the reason, and gives its slot back`() {
        val t = task(PhaseStatus.PENDING, "backend")
        `when`(
            workspaceManager.prepare(ArgumentMatchers.eq("backend") ?: "backend", ArgumentMatchers.anyString(), anyType(WorkspaceSpec::class.java)),
        ).thenThrow(IllegalStateException("git worktree add failed for backend/ACME-60-AI-fix: invalid reference: main"))
        deliveryService.startPhase(t.id!!)

        held.run()

        assertThat(launched).isEmpty()
        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.FAILED)
        assertThat(t.startRequestedAt).isNull()
        assertThat(taskLog.textAppendedTo(t))
            .contains(
                "\n--- start failed: git worktree add failed for backend/ACME-60-AI-fix: invalid reference: main; Retry & continue sends it again ---\n",
            )
        verify(agentSessionManager).releaseSlot(anyType(SlotReservation::class.java))
        assertThat(starts.isPreparing(t.id!!)).isFalse()
    }

    // ── Cancelling ──────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `Stop while a start is being prepared cancels it - nothing launches, and the phase is stopped`() {
        val t = task(PhaseStatus.PENDING, "backend")
        deliveryService.startPhase(t.id!!)

        val response = deliveryService.stopPhase(t.id!!)
        held.run()

        assertThat(launched).isEmpty()
        assertThat(response.phaseStatus).isEqualTo(PhaseStatus.FAILED)
        assertThat(response.preparingSince).describedAs("a stopped task is not being prepared").isNull()
        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.FAILED)
        assertThat(taskLog.textAppendedTo(t))
            .contains("\n--- STOPPED by kate@acme.example ---\n", "\n--- start abandoned: stopped by kate@acme.example ---\n")
        verify(repository, never()).save(anyType(DeliveryTask::class.java))
    }

    /** The delete tears down the worktrees the worker may be preparing: it waits for the worker to leave them first. */
    @Test
    fun `deleting a task cancels the start being prepared and waits for its worker before tearing anything down`() {
        val t = task(PhaseStatus.RUNNING, "backend")
        val start = starts.begin(t.id!!, t.issueKey)
        val events = Collections.synchronizedList(mutableListOf<String>())
        // The worker's git step: it reaches its next check once the cancel is there, and gives the start up.
        starts.handOff(start) {
            while (start.cancellation == null) Thread.sleep(5)
            events += "worker gave up: ${start.cancellation}"
        }
        `when`(externalAgentDispatchService.abandonActive(t.id!!, "task deleted")).thenAnswer { events += "teardown" }
        val worker = Thread { held.run() }.apply { start() }

        deliveryService.delete(t.id!!, cascade = false)

        worker.join(5_000)
        assertThat(events).containsExactly("worker gave up: the task is being deleted", "teardown")
        verify(repository).delete(t)
    }

    @Test
    fun `deleting a task whose start's worker is still in its git work is refused, with nothing deleted`() {
        val t = task(PhaseStatus.PENDING, "backend")
        deliveryService.startPhase(t.id!!)
        starts.cancelWait = Duration.ofMillis(100)

        assertThatThrownBy { deliveryService.delete(t.id!!, cascade = false) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage("ACME-60 is still preparing a start; try again in a minute.")
        verify(repository, never()).delete(anyType(DeliveryTask::class.java))
        verify(externalAgentDispatchService, never()).abandonActive(anyUuid(), ArgumentMatchers.anyString())

        held.run()
        assertThat(launched).describedAs("the start stays cancelled").isEmpty()
    }

    /** A Stop cancelled the start; its worker is still in a fetch. The delete is refused, and says what is in the way. */
    @Test
    fun `deleting a task whose stopped start is still winding down is refused, and says so`() {
        val t = task(PhaseStatus.PENDING, "backend")
        deliveryService.startPhase(t.id!!)
        deliveryService.stopPhase(t.id!!)
        starts.cancelWait = Duration.ofMillis(100)

        assertThatThrownBy { deliveryService.delete(t.id!!, cascade = false) }
            .isInstanceOf(CancelledStartWindingDown::class.java)
            .hasMessage("A cancelled start of ACME-60 is still winding down; try again in a minute.")
        verify(repository, never()).delete(anyType(DeliveryTask::class.java))
    }

    // ── What a retry needs, kept until the session launches ────────────────────────────────────────────────────

    @Test
    fun `an accepted start keeps what a retry needs - the mode, the guidance, the hooks and the phase's skills`() {
        val t = task(PhaseStatus.WAITING_APPROVAL, "backend").apply { skillPhases = "IMPLEMENT" }

        deliveryService.requestChanges(t.id!!, "rename the column", null)

        assertThat(StartRequest.decode(t.startRequest)).isEqualTo(
            StartRequest(
                phase = DeliveryPhase.IMPLEMENT,
                guidance = PhaseGuidance("rename the column", PhaseGuidance.Kind.CHANGES),
                skillsOn = true,
                runPreStartHooks = false,
                continueMode = false,
                clearsDiscardedAttempts = true,
            ),
        )
    }

    @Test
    fun `the kept start is cleared once its session launches`() {
        val t = task(PhaseStatus.PENDING, "backend")
        deliveryService.startPhase(t.id!!)

        held.run()

        assertThat(launched).hasSize(1)
        assertThat(t.startRequest).isNull()
    }

    /** One reading of the project's skills per start: the prompt lists it, the log line says it, and the run's links are made from it. */
    @Test
    fun `a start reads its project's skills once, for its prompt, its log line and its run`() {
        val skill =
            MappedSkill(
                phase = DeliveryPhase.IMPLEMENT,
                mode = SkillMode.REQUIRE,
                skillId = UUID.randomUUID(),
                name = "investigate",
                description = "Finds the cause first.",
                collectionId = UUID.randomUUID(),
                collection = "gstack",
                path = "investigate",
                status = SkillStatus.READY,
                needsTests = false,
                hasScripts = false,
            )
        val read = RunSkills(listOf(skill), runTests = true)
        var reads = 0
        val mapped =
            Mockito.mock(ProjectMappedSkills::class.java) { call ->
                when (call.method.name) {
                    "forRun" -> read.also { reads++ }
                    "summaryFor" -> (call.arguments[2] as RunSkills?)?.summaryFor(call.arguments[0] as DeliveryPhase)
                    else -> null
                }
            }
        deliveryService = deliveryService(mappedSkills = mapped)
        val t = task(PhaseStatus.PENDING, "backend").apply { skillPhases = "IMPLEMENT" }

        deliveryService.startPhase(t.id!!)
        held.run()

        val spec = launched.single()
        assertThat(spec.skills).isSameAs(read)
        assertThat(spec.prompt).contains("investigate")
        assertThat(taskLog.textAppendedTo(t)).contains("--- Skills on for IMPLEMENT: required investigate ---\n")
        assertThat(reads).isEqualTo(1)
    }

    @Test
    fun `a failed preparation keeps the start, and the log says Retry and continue sends it again`() {
        val t = task(PhaseStatus.PENDING, "backend")
        failFirstWorkspace()
        deliveryService.startPhase(t.id!!)

        held.run()

        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.FAILED)
        assertThat(StartRequest.decode(t.startRequest)?.runPreStartHooks).isTrue()
        assertThat(taskLog.textAppendedTo(t))
            .contains("\n--- start failed: git worktree add failed for backend; Retry & continue sends it again ---\n")
    }

    /** What the failed start carried — here a Request Changes text — used to be lost: the retry ran in continue mode. */
    @Test
    fun `Retry and continue on a start that never reached its session sends that start again, not continue mode`() {
        val t = task(PhaseStatus.WAITING_APPROVAL, "backend")
        failFirstWorkspace()
        deliveryService.requestChanges(t.id!!, "rename the column", null)
        held.run()

        deliveryService.continuePhase(t.id!!)
        held.run()

        assertThat(launched.single().prompt).contains("rename the column").doesNotContain("this phase was interrupted")
        assertThat(taskLog.textAppendedTo(t)).contains("\n--- RETRY & CONTINUE: the start that never reached its session, sent again ---\n")
        assertThat(t.feedbackHistory).describedAs("the request is the same one, recorded once").hasSize(1)
        assertThat(t.startRequest).isNull()
    }

    @Test
    fun `a first start sent again runs its start hooks again`() {
        val t = task(PhaseStatus.PENDING, "backend")
        failFirstWorkspace()
        deliveryService.startPhase(t.id!!)
        held.run()

        deliveryService.continuePhase(t.id!!)
        held.run()

        verify(deliveryLifecycleService, Mockito.times(2)).onPhaseStart(anyType(DeliveryTask::class.java), anyType(DeliveryRepoTarget::class.java))
        assertThat(launched.single().prompt).doesNotContain("this phase was interrupted")
    }

    @Test
    fun `Retry and continue on a phase whose session ran continues it`() {
        val t = task(PhaseStatus.FAILED, "backend")

        deliveryService.continuePhase(t.id!!)
        held.run()

        assertThat(launched.single().prompt).contains("this phase was interrupted")
        assertThat(taskLog.textAppendedTo(t)).contains("\n--- RETRY & CONTINUE ---\n")
    }

    @Test
    fun `a kept start of another phase is not sent again`() {
        val t = task(PhaseStatus.FAILED, "backend")
        t.startRequest =
            StartRequest(
                phase = DeliveryPhase.PLAN,
                guidance = PhaseGuidance("split the plan", PhaseGuidance.Kind.CHANGES),
                skillsOn = false,
                runPreStartHooks = false,
                continueMode = false,
                clearsDiscardedAttempts = false,
            ).encode()

        deliveryService.continuePhase(t.id!!)
        held.run()

        assertThat(launched.single().prompt).contains("this phase was interrupted").doesNotContain("split the plan")
    }

    @Test
    fun `approving a phase forgets a start of it that never reached its session`() {
        val t = task(PhaseStatus.FAILED, "backend")
        t.startRequest =
            StartRequest(
                phase = DeliveryPhase.IMPLEMENT,
                guidance = null,
                skillsOn = false,
                runPreStartHooks = true,
                continueMode = false,
                clearsDiscardedAttempts = true,
            ).encode()
        t.phaseStatus = PhaseStatus.WAITING_APPROVAL

        deliveryService.advancePhase(t.id!!)

        assertThat(t.phase).isEqualTo(DeliveryPhase.REVIEW)
        assertThat(t.startRequest).isNull()
    }

    /** The session manager refused the launch: the start never reached its session, so a Retry & continue sends it again. */
    @Test
    fun `a launch the session manager refuses keeps the start for a Retry and continue`() {
        val t = task(PhaseStatus.WAITING_APPROVAL, "backend")
        launches = false
        deliveryService.requestChanges(t.id!!, "rename the column", null)

        held.run()

        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.FAILED)
        assertThat(StartRequest.decode(t.startRequest)?.guidance?.text).isEqualTo("rename the column")
    }

    /** The first workspace preparation fails; the ones after it work. */
    private fun failFirstWorkspace() {
        `when`(workspaceManager.prepare(ArgumentMatchers.anyString(), ArgumentMatchers.anyString(), anyType(WorkspaceSpec::class.java)))
            .thenThrow(IllegalStateException("git worktree add failed for backend"))
            .thenAnswer { ".worktrees/${it.arguments[0] as String}" }
    }

    // ── Refusals ────────────────────────────────────────────────────────────────────────────────────────────────

    /** A start accepted during the delete's teardown would prepare the worktrees the delete is removing. */
    @Test
    fun `a start asked for while the task is being deleted is refused`() {
        val t = task(PhaseStatus.PENDING, "backend")
        var refusal: Throwable? = null
        `when`(externalAgentDispatchService.abandonActive(t.id!!, "task deleted")).thenAnswer {
            refusal = runCatching { deliveryService.startPhase(t.id!!) }.exceptionOrNull()
            null
        }

        deliveryService.delete(t.id!!, cascade = false)

        assertThat(refusal).isInstanceOf(TaskBeingTornDown::class.java)
        assertThat(held.waiting).isZero()
        verify(repository).delete(t)
    }

    /** Retry & continue has no status guard: on a phase an agent runs it would queue the work while a local start prepares it. */
    @Test
    fun `Retry and continue on a phase an agent runs is refused while a local start of the task is being prepared`() {
        val t = task(PhaseStatus.RUNNING, "backend").apply { phaseExecutors = "IMPLEMENT=external" }
        starts.begin(t.id!!, t.issueKey)

        assertThatThrownBy { deliveryService.continuePhase(t.id!!) }.isInstanceOf(StartAlreadyBeingPrepared::class.java)

        verify(externalAgentDispatchService, never()).retryPhase(
            anyType(DeliveryTask::class.java),
            ArgumentMatchers.anyString(),
            anyType(ExecutorChoice::class.java),
        )
        verify(repository, never()).save(anyType(DeliveryTask::class.java))
    }

    /** RUNNING with no session behind it, and refused for want of a slot: left so, the watchdog restarted it twenty minutes later. */
    @Test
    fun `Retry and continue on a hung phase that gets no session slot leaves it FAILED with the reason`() {
        val t = task(PhaseStatus.RUNNING, "backend")
        `when`(agentSessionManager.reserveSlot(t.id!!)).thenThrow(NoFreeSessionSlot(2))

        assertThatThrownBy { deliveryService.retryAndContinue(t.id!!) }.isInstanceOf(NoFreeSessionSlot::class.java)

        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.FAILED)
        assertThat(
            taskLog.textAppendedTo(t),
        ).contains("\n--- Retry & continue was refused: No free session slot: all 2 session slots of the server are in use. ---\n")
    }

    /**
     * The idle watchdog and the startup pass restart a RUNNING phase by continuing it, and when no slot is free they fail it
     * themselves, with a reason of their own: the continue writes nothing, or the phase's log says the refusal twice.
     */
    @Test
    fun `a continue refused for want of a slot writes nothing on a RUNNING phase, and leaves it to whoever asked`() {
        val t = task(PhaseStatus.RUNNING, "backend")
        `when`(agentSessionManager.reserveSlot(t.id!!)).thenThrow(NoFreeSessionSlot(2))

        assertThatThrownBy { deliveryService.continuePhase(t.id!!) }.isInstanceOf(NoFreeSessionSlot::class.java)

        nothingWritten(t, PhaseStatus.RUNNING)
    }

    @Test
    fun `Retry and continue refused for want of a slot leaves a FAILED phase as it was`() {
        val t = task(PhaseStatus.FAILED, "backend")
        `when`(agentSessionManager.reserveSlot(t.id!!)).thenThrow(NoFreeSessionSlot(2))

        assertThatThrownBy { deliveryService.retryAndContinue(t.id!!) }.isInstanceOf(NoFreeSessionSlot::class.java)

        nothingWritten(t, PhaseStatus.FAILED)
    }

    @Test
    fun `Retry and continue refused for want of a slot leaves alone a task a session runs on`() {
        val t = task(PhaseStatus.RUNNING, "backend")
        `when`(agentSessionManager.reserveSlot(t.id!!)).thenThrow(NoFreeSessionSlot(2))
        `when`(agentSessionManager.isSessionActive(t.id!!)).thenReturn(true)

        assertThatThrownBy { deliveryService.retryAndContinue(t.id!!) }.isInstanceOf(NoFreeSessionSlot::class.java)

        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.RUNNING)
    }

    // ── The pool, and the portal shutting down ─────────────────────────────────────────────────────────────────

    @Test
    fun `a start the pool will not take fails the phase with the reason, and gives back its slot`() {
        val t = task(PhaseStatus.PENDING, "backend")
        held.refusal = IllegalStateException("the pool is broken")

        deliveryService.startPhase(t.id!!)

        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.FAILED)
        assertThat(t.startRequestedAt).isNull()
        assertThat(t.startRequest).describedAs("kept for a Retry & continue").isNotNull()
        assertThat(taskLog.textAppendedTo(t))
            .contains("\n--- start failed: the start could not be handed to a worker: the pool is broken; Retry & continue sends it again ---\n")
        verify(agentSessionManager).releaseSlot(anyType(SlotReservation::class.java))
        assertThat(starts.startOf(t.id!!)).isNull()
    }

    @Test
    fun `a start refused by a pool that is shutting down says so`() {
        val t = task(PhaseStatus.PENDING, "backend")
        held.refusal = RejectedExecutionException("Task rejected from java.util.concurrent.ThreadPoolExecutor@1")

        deliveryService.startPhase(t.id!!)

        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.FAILED)
        assertThat(taskLog.textAppendedTo(t)).contains("--- start failed: the start could not be handed to a worker: the portal is shutting down;")
    }

    /** The startup reconciler reports a start the portal went down in the middle of; a worker cut short must not pre-empt it. */
    @Test
    fun `a worker interrupted while the portal shuts down leaves the task to the startup reconciler`() {
        val t = task(PhaseStatus.PENDING, "backend")
        deliveryService.startPhase(t.id!!)
        val marker = t.startRequestedAt
        `when`(workspaceManager.prepare(ArgumentMatchers.anyString(), ArgumentMatchers.anyString(), anyType(WorkspaceSpec::class.java)))
            .thenAnswer { throw InterruptedException("git fetch interrupted") }
        held.shuttingDown = true

        held.run()

        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.RUNNING)
        assertThat(t.startRequestedAt).describedAs("the marker the reconciler reads").isEqualTo(marker)
        assertThat(taskLog.textAppendedTo(t)).doesNotContain("start failed")
        assertThat(launched).isEmpty()
    }

    @Test
    fun `a worker interrupted while the portal runs on fails the phase as any failure does`() {
        val t = task(PhaseStatus.PENDING, "backend")
        deliveryService.startPhase(t.id!!)
        `when`(workspaceManager.prepare(ArgumentMatchers.anyString(), ArgumentMatchers.anyString(), anyType(WorkspaceSpec::class.java)))
            .thenAnswer { throw InterruptedException("git fetch interrupted") }

        held.run()

        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.FAILED)
        assertThat(taskLog.textAppendedTo(t)).contains("--- start failed: git fetch interrupted;")
    }

    /** A sibling repository is prepared best-effort — but an interrupt is not a sibling's problem, it is the worker's. */
    @Test
    fun `an interrupt while a sibling repository is prepared is not swallowed`() {
        val t = task(PhaseStatus.PENDING, "backend", "listener")
        deliveryService.startPhase(t.id!!)
        `when`(
            workspaceManager.prepare(ArgumentMatchers.eq("listener") ?: "listener", ArgumentMatchers.anyString(), anyType(WorkspaceSpec::class.java)),
        ).thenAnswer { throw InterruptedException("git fetch interrupted") }
        held.shuttingDown = true

        held.run()

        verify(
            workspaceManager,
            never(),
        ).prepare(ArgumentMatchers.eq("backend") ?: "backend", ArgumentMatchers.anyString(), anyType(WorkspaceSpec::class.java))
        assertThat(launched).isEmpty()
        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.RUNNING)
    }

    // ── A cancelled start whose canceller backed out ───────────────────────────────────────────────────────────

    /**
     * The delete cancelled the start, waited, and answered 409 with nothing written: the task was RUNNING with nothing
     * behind it once the worker gave up, and the watchdog restarted the phase twenty minutes later.
     */
    @Test
    fun `a start cancelled by a delete that backed out leaves the phase FAILED once its worker gives up`() {
        val t = task(PhaseStatus.PENDING, "backend")
        deliveryService.startPhase(t.id!!)
        starts.cancelWait = Duration.ofMillis(100)
        assertThatThrownBy { deliveryService.delete(t.id!!, cascade = false) }.isInstanceOf(StillPreparingAStart::class.java)
        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.RUNNING)

        held.run()

        assertThat(launched).isEmpty()
        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.FAILED)
        assertThat(t.startRequestedAt).isNull()
        assertThat(taskLog.textAppendedTo(t)).contains("\n--- start abandoned: the task is being deleted ---\n")
    }

    @Test
    fun `a cancelled start does not fail a task a session runs on`() {
        val t = task(PhaseStatus.PENDING, "backend")
        deliveryService.startPhase(t.id!!)
        starts.cancel(t.id!!, "stopped")
        `when`(agentSessionManager.isSessionActive(t.id!!)).thenReturn(true)

        held.run()

        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.RUNNING)
        assertThat(t.startRequestedAt).isNull()
    }

    /** A Stop that came between the start taking its place and writing the task: the start must not go ahead regardless. */
    @Test
    fun `a start cancelled before its accept wrote the task is refused, with nothing written`() {
        val t = task(PhaseStatus.PENDING, "backend")
        `when`(agentSessionManager.reserveSlot(t.id!!)).thenAnswer {
            starts.cancel(t.id!!, "stopped by kate@acme.example")
            SlotReservation(t.id!!)
        }

        assertThatThrownBy { deliveryService.startPhase(t.id!!) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage("The start of ACME-60 was cancelled before it was accepted: stopped by kate@acme.example.")
        nothingWritten(t, PhaseStatus.PENDING)
        assertThat(held.waiting).isZero()
        assertThat(starts.startOf(t.id!!)).isNull()
    }

    // ── A worker writes only onto the task its start still owns ────────────────────────────────────────────────

    @Test
    fun `the marker an accepted start writes is its own accept time`() {
        val t = task(PhaseStatus.PENDING, "backend")

        val response = deliveryService.startPhase(t.id!!)

        assertThat(response.preparingSince).isEqualTo(starts.startOf(t.id!!)!!.acceptedAt)
    }

    /** Stop, then Retry & continue while the stopped start's worker was still at its work: that worker's end is not the task's. */
    @Test
    fun `the worker of a stopped start that a retry replaced writes nothing onto the task`() {
        val t = task(PhaseStatus.PENDING, "backend")
        deliveryService.startPhase(t.id!!)
        starts.cancel(t.id!!, "stopped by kate@acme.example")
        deliveryService.continuePhase(t.id!!)
        val retried = t.startRequestedAt

        held.run()

        assertThat(launched).describedAs("the retry's session, and only that").hasSize(1)
        assertThat(markerAtLaunch.single()).isNull()
        assertThat(taskLog.textAppendedTo(t)).doesNotContain("start abandoned")
        assertThat(retried).isNotNull()
        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.RUNNING)
    }

    /**
     * The watchdog gave up on a start stuck in a fetch, and somebody pressed Retry & continue; then the fetch failed. The
     * stuck worker's failure used to set the retried task FAILED under the retry that owns it.
     */
    @Test
    fun `a late worker's failure does not overwrite a newer start`() {
        val t = task(PhaseStatus.PENDING, "backend")
        deliveryService.startPhase(t.id!!)
        val stuck = starts.startOf(t.id!!)!!
        var retried: Instant? = null
        `when`(workspaceManager.prepare(ArgumentMatchers.anyString(), ArgumentMatchers.anyString(), anyType(WorkspaceSpec::class.java)))
            .thenAnswer {
                // The watchdog's verdict on the stuck start, and the retry that followed — while its fetch was hanging.
                starts.expire(stuck, "start failed: still preparing after 31 min")
                t.phaseStatus = PhaseStatus.FAILED
                t.startRequestedAt = null
                deliveryService.continuePhase(t.id!!)
                retried = t.startRequestedAt
                throw IllegalStateException("git fetch timed out after 15 min and was stopped")
            }.thenAnswer { ".worktrees/${it.arguments[0] as String}" }

        held.run()

        assertThat(t.phaseStatus).describedAs("the retry's RUNNING stands").isEqualTo(PhaseStatus.RUNNING)
        assertThat(t.startRequestedAt).isEqualTo(retried)
        assertThat(taskLog.textAppendedTo(t)).doesNotContain("start failed")
        held.run()
        assertThat(launched).describedAs("the retry launches").hasSize(1)
    }

    /** Somebody decided about the task without cancelling its start: the launch, checked under the start's lock, sees it. */
    @Test
    fun `a start whose task no longer carries its marker does not launch`() {
        val t = task(PhaseStatus.PENDING, "backend")
        deliveryService.startPhase(t.id!!)
        t.startRequestedAt = null

        held.run()

        assertThat(launched).isEmpty()
        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.RUNNING)
        assertThat(taskLog.textAppendedTo(t)).contains("\n--- start abandoned: the task is no longer waiting for this start ---\n")
    }

    @Test
    fun `a launch the session manager refuses fails the phase with the reason`() {
        val t = task(PhaseStatus.PENDING, "backend")
        launches = false
        deliveryService.startPhase(t.id!!)

        held.run()

        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.FAILED)
        assertThat(taskLog.textAppendedTo(t)).contains("--- start failed: Could not start Claude session")
        assertThat(starts.isPreparing(t.id!!)).isFalse()
    }

    private companion object {
        const val REFUSED = "Sessions of Acme do not run on this server — give the phase to your own agent (Settings → Agents)"
    }
}
