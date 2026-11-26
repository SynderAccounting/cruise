package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.docs.DocumentStorageTargets
import com.synder.cruise.delivery.docs.PhaseDocumentStore
import com.synder.cruise.delivery.docs.PhaseDocumentWorkspace
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.execution.PhaseExecutor
import com.synder.cruise.delivery.external.service.ExternalAgentDispatchService
import com.synder.cruise.delivery.external.service.PhaseExecutorPolicyService
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixPrRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixRepository
import com.synder.cruise.delivery.repository.DeliveryRepoTargetRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.sources.canonicalSourceSettings
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.io.File
import java.util.Collections
import java.util.Optional
import java.util.UUID
import java.util.concurrent.ForkJoinPool
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

// Kotlin-safe matchers: ArgumentMatchers.any*() returns null, which a non-null parameter type rejects.
private fun anyStr(): String = ArgumentMatchers.anyString() ?: ""

private fun eqStr(value: String): String = ArgumentMatchers.eq(value) ?: value

/**
 * The Documents tab blocks on this call, and the documents that do not exist yet are the majority for most
 * of a task's life — so what matters is how many GitHub requests a miss costs.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PhaseDocumentsTest {
    @Mock lateinit var repository: DeliveryTaskRepository

    private val taskLog by lazy { taskLogSpy(repository) }

    @Mock lateinit var jiraClient: JiraClient

    @Mock lateinit var agentSessionManager: AgentSessionManager

    @Mock lateinit var gitHubClient: GitHubClient

    @Mock lateinit var deliveryLifecycleService: DeliveryLifecycleService

    @Mock lateinit var deliverySettingsResolver: DeliverySettingsResolver

    @Mock lateinit var phasesResolver: DeliveryPhasesResolver

    @Mock lateinit var workspaceManager: SessionWorkspaceManager

    @Mock lateinit var repoTargetRepository: DeliveryRepoTargetRepository

    @Mock lateinit var repoTargetTeardownService: RepoTargetTeardownService

    @Mock lateinit var qaDeployService: QaDeployService

    private val documentStore = Mockito.mock(PhaseDocumentStore::class.java)

    private lateinit var deliveryService: DeliveryService

    private val taskId: UUID = UUID.fromString("00000000-0000-0000-0000-0000000000aa")

    @BeforeEach
    fun setUp() {
        deliveryService =
            DeliveryService(
                repository,
                jiraClient,
                agentSessionManager,
                gitHubClient,
                deliveryLifecycleService,
                deliverySettingsResolver,
                phasesResolver,
                workspaceManager,
                Mockito.mock(PhaseDocumentWorkspace::class.java),
                repoTargetRepository,
                repoTargetTeardownService,
                noPersonalTokens(),
                troubleRecorder(taskLog = taskLog),
                qaDeployService,
                JiraPhaseContextReader(
                    jiraClient,
                    JiraImageStore(jiraClient, deliverySettingsResolver),
                    noFigma(),
                    deliverySettingsResolver,
                    canonicalSourceSettings(),
                ),
                Mockito.mock(ReviewHandoffService::class.java),
                Mockito.mock(DeliveryBugFixRepository::class.java),
                Mockito.mock(DeliveryBugFixPrRepository::class.java),
                Mockito.mock(PhaseExecutor::class.java),
                Mockito.mock(ExternalAgentDispatchService::class.java),
                // A real policy over fresh mocks: an unstubbed resolver reads as "local", which is the default every
                // one of these tests assumes — a mocked policy would hand back null and NPE on .external.
                PhaseExecutorPolicyService(
                    Mockito.mock(DeliverySettingsResolver::class.java),
                    Mockito.mock(DeliveryAgentRepository::class.java),
                ),
                Mockito.mock(PhaseExecutionRepository::class.java),
                documentStore,
                Mockito.mock(DocumentStorageTargets::class.java),
                PhaseTimeline(taskWriter(repository), taskLog),
                taskLog,
                taskWriter(repository),
                startsInPlace(agentSessionManager),
                Mockito.mock(JiraHandoverService::class.java),
            )
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("backend")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("acme-org")
        // Nothing on disk: every document has to come from the branch.
        `when`(workspaceManager.sessionDir(anyStr(), anyStr())).thenReturn(File("/nonexistent-workspace"))
    }

    private fun taskWithRepos(vararg repos: String): DeliveryTask {
        val task =
            DeliveryTask(
                issueKey = "ACME-7",
                phase = DeliveryPhase.DESIGN,
                phaseStatus = PhaseStatus.COMPLETED,
            )
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(task, taskId)
        task.repoTargets.addAll(repos.map { DeliveryRepoTarget(taskId = taskId, repo = it, branch = "ACME-7") })
        `when`(repository.findById(taskId)).thenReturn(Optional.of(task))
        return task
    }

    @Test
    fun `one listing per repo, and content only for the documents that are there`() {
        taskWithRepos("backend", "web")
        `when`(gitHubClient.listDirectoryFileNames(anyStr(), anyStr(), anyStr(), anyStr()))
            .thenReturn(listOf("research.md", "design.md"))
        `when`(gitHubClient.getFileContent(anyStr(), anyStr(), anyStr(), anyStr())).thenReturn("# doc")

        val docs = deliveryService.getPhaseDocuments(taskId)

        assertEquals(listOf("RESEARCH", "DESIGN", "RESEARCH", "DESIGN"), docs.map { it.phase })
        assertEquals(listOf("backend", "backend", "web", "web"), docs.map { it.repo })
        verify(gitHubClient, times(2)).listDirectoryFileNames(anyStr(), anyStr(), eqStr("docs/ACME-7"), eqStr("ACME-7"))
        // Four reads, not ten: the three phases with no document cost nothing beyond the listing.
        verify(gitHubClient, times(4)).getFileContent(anyStr(), anyStr(), anyStr(), anyStr())
        verify(gitHubClient, never()).getFileContent(anyStr(), anyStr(), eqStr("docs/ACME-7/plan.md"), anyStr())
    }

    @Test
    fun `a branch with no docs directory costs a single request`() {
        taskWithRepos("backend")
        `when`(gitHubClient.listDirectoryFileNames(anyStr(), anyStr(), anyStr(), anyStr())).thenReturn(emptyList())

        assertEquals(emptyList<String>(), deliveryService.getPhaseDocuments(taskId).map { it.phase })

        verify(gitHubClient, times(1)).listDirectoryFileNames(anyStr(), anyStr(), anyStr(), anyStr())
        verify(gitHubClient, never()).getFileContent(anyStr(), anyStr(), anyStr(), anyStr())
    }

    @Test
    fun `a GitHub failure leaves the tab empty rather than failing the request`() {
        taskWithRepos("backend")
        `when`(gitHubClient.listDirectoryFileNames(anyStr(), anyStr(), anyStr(), anyStr()))
            .thenThrow(RuntimeException("bad credentials"))

        assertEquals(emptyList<String>(), deliveryService.getPhaseDocuments(taskId).map { it.phase })
    }

    /**
     * S3 taken off the targets with its settings still filled in: a document only it holds is still on the tab — after
     * the branch, whose copy was written since the switch and wins.
     */
    @Test
    fun `a document only a store no longer selected holds is shown, and the branch's copy wins over it`() {
        taskWithRepos("backend")
        val retired = Mockito.mock(PhaseDocumentStore::class.java)
        `when`(documentStore.retired()).thenReturn(retired)
        `when`(gitHubClient.listDirectoryFileNames(anyStr(), anyStr(), anyStr(), anyStr())).thenReturn(listOf("design.md"))
        `when`(gitHubClient.getFileContent(anyStr(), anyStr(), eqStr("docs/ACME-7/design.md"), anyStr())).thenReturn("design on the branch")
        `when`(retired.read("ACME-7", "backend", "research.md")).thenReturn("research only S3 has")
        `when`(retired.read("ACME-7", "backend", "design.md")).thenReturn("design from before the switch")
        `when`(retired.sourceName()).thenReturn("s3")

        val docs = deliveryService.getPhaseDocuments(taskId)

        assertEquals(listOf("RESEARCH" to "s3", "DESIGN" to "github"), docs.map { it.phase to it.source })
        assertEquals("design on the branch", docs.single { it.phase == "DESIGN" }.content)
    }

    @Test
    fun `a task without repositories asks GitHub nothing`() {
        taskWithRepos()

        assertEquals(emptyList<String>(), deliveryService.getPhaseDocuments(taskId).map { it.phase })

        verify(gitHubClient, never()).listDirectoryFileNames(anyStr(), anyStr(), anyStr(), anyStr())
    }

    /**
     * The repositories are looked up in parallel, off the request's thread: each lookup still reads its project's
     * directories. [ForkJoinPool.commonPool] backs `parallelStream()`, so proving a hand-over really happened —
     * rather than the stream quietly running every element on the caller's own thread, which would make the tenant
     * assertion below trivially true for the wrong reason — means also seeing a worker thread do some of the work.
     *
     * Needs the common pool to have at least one worker thread of its own: on a single-core box its parallelism is
     * 0 and every element runs on the caller, so the hand-over this test is about cannot happen at all — the
     * assumption skips the test there instead of failing it. Eight repos and the 20 ms per-lookup delay are already
     * enough to make the fork happen reliably whenever the pool does have workers.
     */
    @Test
    fun `every repository's documents are looked up as the project that asked`() {
        assumeTrue(ForkJoinPool.getCommonPoolParallelism() > 0, "the common pool has no worker threads on this box")
        val acme = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme")
        val repos = (1..8).map { "repo-$it" }
        taskWithRepos(*repos.toTypedArray())
        val caller = Thread.currentThread()
        val seen = Collections.synchronizedList(mutableListOf<Tenant?>())
        val threads = Collections.synchronizedList(mutableListOf<Thread>())
        `when`(workspaceManager.sessionDir(anyStr(), anyStr())).thenAnswer {
            seen += TenantContext.get()
            threads += Thread.currentThread()
            Thread.sleep(20)
            File("/nonexistent-workspace")
        }
        `when`(gitHubClient.listDirectoryFileNames(anyStr(), anyStr(), anyStr(), anyStr())).thenReturn(emptyList())

        TenantContext.run(acme) { deliveryService.getPhaseDocuments(taskId) }

        assertEquals(List(repos.size) { acme }, seen.toList())
        assertTrue(
            threads.any { it !== caller && it.name.startsWith("ForkJoinPool") },
            "every lookup ran on the caller's own thread (${threads.map { it.name }}) — nothing was handed over, " +
                "so this proves nothing about TenantContext.run",
        )
    }

    /** With no GitHub organization there is no branch to read: the tab answers what the store and the disk have. */
    @Test
    fun `with no GitHub organization the documents are read from the store and the disk alone, and GitHub is not asked`() {
        taskWithRepos("backend")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn(" ")

        assertEquals(emptyList<String>(), deliveryService.getPhaseDocuments(taskId).map { it.phase })

        verify(gitHubClient, never()).listDirectoryFileNames(anyStr(), anyStr(), anyStr(), anyStr())
    }

    /** A request that runs as nobody hands its lookups over as nobody, not as no tenant set. */
    @Test
    fun `every repository's documents are looked up as nobody when nobody asked`() {
        assumeTrue(ForkJoinPool.getCommonPoolParallelism() > 0, "the common pool has no worker threads on this box")
        val repos = (1..8).map { "repo-$it" }
        taskWithRepos(*repos.toTypedArray())
        val caller = Thread.currentThread()
        val seen = Collections.synchronizedList(mutableListOf<Boolean>())
        val threads = Collections.synchronizedList(mutableListOf<Thread>())
        `when`(workspaceManager.sessionDir(anyStr(), anyStr())).thenAnswer {
            seen += TenantContext.get() == null && TenantContext.isNobody()
            threads += Thread.currentThread()
            Thread.sleep(20)
            File("/nonexistent-workspace")
        }
        `when`(gitHubClient.listDirectoryFileNames(anyStr(), anyStr(), anyStr(), anyStr())).thenReturn(emptyList())

        TenantContext.runAsNobody { deliveryService.getPhaseDocuments(taskId) }

        assertEquals(List(repos.size) { true }, seen.toList())
        assertTrue(threads.any { it !== caller && it.name.startsWith("ForkJoinPool") }, "every lookup ran on the caller's own thread")
    }
}
