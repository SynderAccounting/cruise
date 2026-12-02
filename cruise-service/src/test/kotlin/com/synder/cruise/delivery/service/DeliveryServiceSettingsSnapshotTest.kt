package com.synder.cruise.delivery.service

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
import com.synder.cruise.delivery.external.service.ExternalAgentDispatchService
import com.synder.cruise.delivery.external.service.PhaseExecutorPolicyService
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixPrRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixRepository
import com.synder.cruise.delivery.repository.DeliveryRepoTargetRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.delivery.snapshot.service.TaskSettingsSnapshotsService
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.sources.canonicalSourceSettings
import java.io.File
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentMatchers
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoMoreInteractions
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder

@Suppress("UNCHECKED_CAST")
private fun <T> anyType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

private fun anyCallback(): ((UUID, Boolean) -> Unit)? = ArgumentMatchers.any()

/**
 * Where a task's settings snapshot is taken: in the write that accepts its start — a local one and an external
 * one alike — through the one call that writes version 1 only for a task that has none, which Request Changes and a Full
 * rework's relaunch make too. The snapshot service is a mock here: what it writes is TaskSettingsSnapshotsServiceIntegrationTest's.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DeliveryServiceSettingsSnapshotTest {
    @Mock lateinit var repository: DeliveryTaskRepository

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

    @Mock lateinit var taskSettingsSnapshotsService: TaskSettingsSnapshotsService

    @TempDir lateinit var reposDir: File

    private val taskLog by lazy { taskLogSpy(repository) }

    private val transactions = RecordedTransactions()

    private val held = HeldStarts()

    private lateinit var deliveryService: DeliveryService

    /** What the transactions had done when the snapshot was asked for, once per time it was. */
    private val transactionsAtSnapshot = mutableListOf<List<String>>()

    private var current: DeliveryTask? = null

    @BeforeEach
    fun setUp() {
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(reposDir.absolutePath)
        `when`(settings.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("backend")
        `when`(settings.getString(DeliverySettingKeys.BASE_BRANCH, "")).thenReturn("main")
        `when`(settings.getString(DeliverySettingKeys.REVIEWERS_FRONTEND, "")).thenReturn("")
        `when`(settings.getString(DeliverySettingKeys.PR_TITLE_FORMAT, "{issueKey} [AI]: {description}"))
            .thenReturn("{issueKey} [AI]: {description}")
        `when`(repository.findById(anyType(UUID::class.java))).thenAnswer { Optional.ofNullable(current) }
        `when`(repository.save(anyType(DeliveryTask::class.java))).thenAnswer { it.arguments[0] }
        `when`(jiraClient.getIssue(ArgumentMatchers.anyString())).thenThrow(RuntimeException("offline"))
        `when`(agentSessionManager.engineIdFor(anyType(UUID::class.java), ArgumentMatchers.anyString())).thenReturn(EngineId.CLAUDE.id)
        `when`(phaseExecutor.startForTask(anyType(ExecutionSpec::class.java), anyCallback())).thenReturn(true)
        Mockito
            .doAnswer {
                transactionsAtSnapshot += transactions.events.toList()
                null
            }.`when`(taskSettingsSnapshotsService)
            .ensureAfterCommit(anyType(DeliveryTask::class.java), ArgumentMatchers.nullable(String::class.java))
        SecurityContextHolder.getContext().authentication = UsernamePasswordAuthenticationToken("kate@acme.example", "x", emptyList())
        deliveryService = deliveryService()
    }

    @AfterEach
    fun tearDown() {
        SecurityContextHolder.clearContext()
    }

    private fun deliveryService() =
        DeliveryService(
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
            PhaseExecutorPolicyService(Mockito.mock(DeliverySettingsResolver::class.java), Mockito.mock(DeliveryAgentRepository::class.java)),
            Mockito.mock(PhaseExecutionRepository::class.java),
            Mockito.mock(PhaseDocumentStore::class.java),
            Mockito.mock(DocumentStorageTargets::class.java),
            PhaseTimeline(taskWriter(repository), taskLog),
            taskLog,
            taskWriter(repository, transactions),
            heldStarts(agentSessionManager, held),
            Mockito.mock(JiraHandoverService::class.java),
            taskSettingsSnapshotsService = taskSettingsSnapshotsService,
        )

    /** ACME-61 in IMPLEMENT and [status], on a cloned backend; it is what the repository answers. */
    private fun task(status: PhaseStatus): DeliveryTask {
        val id = UUID.randomUUID()
        val t =
            DeliveryTask(
                issueKey = "ACME-61",
                summary = "Fix the thing",
                phases = "IMPLEMENT,REVIEW",
                phase = DeliveryPhase.IMPLEMENT,
                phaseStatus = status,
            )
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(t, id)
        t.repoTargets.add(DeliveryRepoTarget(taskId = id, repo = "backend", branch = "ACME-61-AI-fix"))
        File(reposDir, "backend/.git").mkdirs()
        current = t
        return t
    }

    @Test
    fun `a local start asks for the snapshot in the write that accepts it, as whoever pressed Start, and preparing it asks for none`() {
        val t = task(PhaseStatus.PENDING)
        `when`(workspaceManager.prepare(ArgumentMatchers.anyString(), ArgumentMatchers.anyString(), anyType(WorkspaceSpec::class.java)))
            .thenThrow(RuntimeException("git fetch failed"))

        deliveryService.startPhase(t.id!!)
        held.run()

        verify(taskSettingsSnapshotsService).ensureAfterCommit(t, "kate@acme.example")
        assertThat(transactionsAtSnapshot).describedAs("inside the accepting write, before it commits").containsExactly(listOf("begin"))
        verify(phaseExecutor, Mockito.never()).startForTask(anyType(ExecutionSpec::class.java), anyCallback())
        // The preparation that failed takes nothing back: the snapshot is the start's, accepted already.
        verifyNoMoreInteractions(taskSettingsSnapshotsService)
    }

    @Test
    fun `an external start asks for the snapshot in the write that accepts it`() {
        val t = task(PhaseStatus.PENDING).apply { phaseExecutors = "IMPLEMENT=external" }
        `when`(
            externalAgentDispatchService.requeuePhase(
                anyType(DeliveryTask::class.java),
                ArgumentMatchers.anyString(),
                anyType(ExternalAgentDispatchService.PhaseRequest::class.java),
            ),
        ).thenReturn(
            PhaseExecution(taskId = t.id, kind = ExecutionKind.PHASE, issueKey = "ACME-61", phaseKey = "IMPLEMENT", state = ExecutionState.PENDING),
        )

        deliveryService.startPhase(t.id!!)

        verify(taskSettingsSnapshotsService).ensureAfterCommit(t, "kate@acme.example")
        assertThat(transactionsAtSnapshot).containsExactly(listOf("begin"))
    }

    /** The one call writes version 1 only for a task that has none: a rework of a task that has one adds nothing. */
    @Test
    fun `Request Changes and a Full rework's relaunch ask through the same call that keeps a task's snapshot`() {
        val t = task(PhaseStatus.WAITING_APPROVAL)

        deliveryService.requestChanges(t.id!!, "rename the column", null)
        t.phaseStatus = PhaseStatus.PENDING
        held.run()
        deliveryService.relaunchAfterFullRework(t.id!!, null)

        verify(taskSettingsSnapshotsService, Mockito.times(2)).ensureAfterCommit(t, "kate@acme.example")
    }
}
