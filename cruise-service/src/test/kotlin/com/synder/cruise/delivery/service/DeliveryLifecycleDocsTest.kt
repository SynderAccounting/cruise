package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.docs.DocumentStorageTargets
import com.synder.cruise.delivery.docs.PhaseDocumentStore
import com.synder.cruise.delivery.docs.PhaseDocumentWorkspace
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.repository.DeliveryInsightRepository
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.sources.collector.service.SourceCollectorService
import java.io.File
import java.time.Duration
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentMatchers
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

/**
 * With a content store on and the branch off the target list, a phase's documents go to the store and
 * NOTHING about them reaches the branch: the commit that used to carry research/design/plan into the pull
 * request is gone.
 */
private fun <T> anyOfType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

/**
 * `eq` for a parameter declared non-null in Kotlin: the matcher itself answers null, and the caller's
 * null-check fires before Mockito ever sees the call. The cast through a nullable type parameter is what
 * keeps the compiler from inserting that check — the same reason [anyOfType] exists.
 */
private fun <T> eqTo(value: T): T = ArgumentMatchers.eq(value) as T

class DeliveryLifecycleDocsTest {
    private val insightRepository: DeliveryInsightRepository = mock(DeliveryInsightRepository::class.java)
    private val jiraClient: JiraClient = mock(JiraClient::class.java)
    private val credentialResolver: CredentialResolver = mock(CredentialResolver::class.java)
    private val settings: DeliverySettingsResolver = mock(DeliverySettingsResolver::class.java)
    private val workspaceManager: SessionWorkspaceManager = mock(SessionWorkspaceManager::class.java)
    private val taskJiraStatusService: TaskJiraStatusService = mock(TaskJiraStatusService::class.java)
    private val taskGitHubTroubleService: TaskGitHubTroubleService = mock(TaskGitHubTroubleService::class.java)
    private val gitExecutor: GitExecutor = mock(GitExecutor::class.java)
    private val phaseDocuments: PhaseDocumentWorkspace = mock(PhaseDocumentWorkspace::class.java)
    private val documentStore: PhaseDocumentStore = mock(PhaseDocumentStore::class.java)
    private val storageTargets: DocumentStorageTargets = mock(DocumentStorageTargets::class.java)

    private lateinit var deliveryLifecycleService: DeliveryLifecycleService

    @BeforeEach
    fun setUp() {
        // Every settings lookup answers with its own default, the idiom the other delivery tests use.
        `when`(settings.getString(anyString(), anyString())).thenAnswer { it.arguments[1] }
        deliveryLifecycleService = lifecycle(gitExecutor)
    }

    /** The service under test, running its git commands through [git]. */
    private fun lifecycle(git: GitExecutor): DeliveryLifecycleService =
        DeliveryLifecycleService(
            insightRepository,
            jiraClient,
            credentialResolver,
            settings,
            workspaceManager,
            taskJiraStatusService,
            taskGitHubTroubleService,
            git,
            phaseDocuments,
            documentStore,
            storageTargets,
            Mockito.mock(SourceCollectorService::class.java),
        )

    @Test
    fun `every phase harvests its documents when the store is on`() {
        `when`(phaseDocuments.enabled()).thenReturn(true)
        val task = task(DeliveryPhase.RESEARCH)
        val target = task.repoTargets.first()
        `when`(workspaceManager.sessionDir("backend", target.branch)).thenReturn(File("/tmp/wt/backend"))

        deliveryLifecycleService.onTargetComplete(task, target)

        verify(phaseDocuments).harvest("CRUISE-1", "backend", File("/tmp/wt/backend/docs/CRUISE-1"))
    }

    @Test
    fun `with the store on and the branch off the list, IMPLEMENT does not commit the documents`() {
        `when`(phaseDocuments.enabled()).thenReturn(true)
        // Explicit, not merely unstubbed: this is the case the test describes, and the other one commits.
        `when`(storageTargets.git()).thenReturn(false)
        val task = task(DeliveryPhase.IMPLEMENT)
        val target = task.repoTargets.first()
        val worktree = File("/tmp/wt/backend")
        `when`(workspaceManager.sessionDir("backend", target.branch)).thenReturn(worktree)
        `when`(phaseDocuments.harvest(anyString(), anyString(), anyOfType(File::class.java))).thenReturn(1)
        `when`(gitExecutor.run(worktree, listOf("rev-parse", "--abbrev-ref", "HEAD"))).thenReturn(GitResult(true, 0, "CRUISE-1-s\n"))
        `when`(gitExecutor.run(worktree, listOf("push", "origin", "CRUISE-1-s"), null)).thenReturn(GitResult(true, 0, ""))

        deliveryLifecycleService.onTargetComplete(task, target)

        // No `git add docs/...` reached the executor: the only git calls a harvested phase makes are the push.
        verify(gitExecutor, Mockito.never())
            .run(anyOfType(File::class.java), eqTo(listOf("add", "docs/CRUISE-1/")))
        verify(gitExecutor).run(worktree, listOf("push", "origin", "CRUISE-1-s"), null)
        // And the directory stays excluded: lifting it would let the agent's next `git add -A` sweep the documents in.
        verify(workspaceManager, Mockito.never())
            .excludeDocuments(anyString(), anyString(), ArgumentMatchers.eq(false))
    }

    /** The setting can change while a phase runs: the directory excluded at its start must not refuse the commit at its end. */
    @Test
    fun `with the branch a target, IMPLEMENT lifts the documents exclusion before committing them`(
        @TempDir worktree: File,
    ) {
        `when`(storageTargets.git()).thenReturn(true)
        val task = task(DeliveryPhase.IMPLEMENT)
        val target = task.repoTargets.first()
        File(worktree, "docs/CRUISE-1").mkdirs()
        `when`(workspaceManager.sessionDir("backend", target.branch)).thenReturn(worktree)

        deliveryLifecycleService.onTargetComplete(task, target)

        verify(workspaceManager).excludeDocuments("backend", "CRUISE-1", false)
    }

    /** Every git command of the documents' commit goes through the executor, which holds each one to its time limit. */
    @Test
    fun `IMPLEMENT commits its documents through the git executor, then pushes them`(
        @TempDir worktree: File,
    ) {
        `when`(storageTargets.git()).thenReturn(true)
        val task = task(DeliveryPhase.IMPLEMENT)
        val target = task.repoTargets.first()
        File(worktree, "docs/CRUISE-1").mkdirs()
        `when`(workspaceManager.sessionDir("backend", target.branch)).thenReturn(worktree)
        `when`(gitExecutor.run(worktree, listOf("rev-parse", "--abbrev-ref", "HEAD"))).thenReturn(GitResult(true, 0, "CRUISE-1-s\n"))
        `when`(gitExecutor.run(worktree, listOf("add", "docs/CRUISE-1/"))).thenReturn(GitResult(true, 0, ""))
        `when`(gitExecutor.run(worktree, listOf("status", "--porcelain", "docs/CRUISE-1/")))
            .thenReturn(GitResult(true, 0, "A  docs/CRUISE-1/plan.md\n"))
        `when`(gitExecutor.run(worktree, listOf("commit", "-m", "CRUISE-1: Implement phase complete"))).thenReturn(GitResult(true, 0, ""))
        `when`(gitExecutor.run(worktree, listOf("push", "origin", "CRUISE-1-s"), null)).thenReturn(GitResult(true, 0, ""))

        deliveryLifecycleService.onTargetComplete(task, target)

        val inOrder = Mockito.inOrder(gitExecutor)
        inOrder.verify(gitExecutor).run(worktree, listOf("add", "docs/CRUISE-1/"))
        inOrder.verify(gitExecutor).run(worktree, listOf("commit", "-m", "CRUISE-1: Implement phase complete"))
        inOrder.verify(gitExecutor).run(worktree, listOf("push", "origin", "CRUISE-1-s"), null)
    }

    /**
     * A git that hangs used to hold the phase's completion for good: its output was read to the end and the process waited
     * for, with no time limit. The executor stops it at its limit, and the commit fails as any failed git command does.
     */
    @Test
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    fun `a git that hangs while the documents are committed is stopped at the executor's time limit`(
        @TempDir worktree: File,
    ) {
        hungGitRepository(worktree, "CRUISE-1-s", "docs/CRUISE-1/implement.md")
        `when`(storageTargets.git()).thenReturn(true)
        val task = task(DeliveryPhase.IMPLEMENT)
        val target = task.repoTargets.first()
        `when`(workspaceManager.sessionDir("backend", target.branch)).thenReturn(worktree)
        val service = lifecycle(gitExecutorTimingOutAfter(Duration.ofSeconds(2)))

        val started = System.nanoTime()
        service.onTargetComplete(task, target)

        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(30))
    }

    @Test
    fun `a repo with no PR counts as complete when its implement doc is in the store`() {
        `when`(phaseDocuments.enabled()).thenReturn(true)
        `when`(documentStore.read("CRUISE-1", "accounting", "implement.md")).thenReturn("no change needed")
        val task = task(DeliveryPhase.IMPLEMENT)
        task.repoTargets.first().prUrl = "https://github.com/org/backend/pull/1"
        task.repoTargets.add(DeliveryRepoTarget(taskId = task.id!!, repo = "accounting", branch = "CRUISE-1-s"))
        `when`(workspaceManager.sessionDir(anyString(), anyString())).thenReturn(File("/tmp/does-not-exist"))

        assertThat(deliveryLifecycleService.implementWorkComplete(task)).isTrue()
    }

    /** A failed implementation's card asks at every read of the list: the disk answers first, and the store, maybe S3, is not asked. */
    @Test
    fun `a repo with no PR counts as complete from its working copy's implement doc without asking the store`(
        @TempDir worktree: File,
    ) {
        File(worktree, "docs/CRUISE-1/implement.md").apply { parentFile.mkdirs() }.writeText("no change needed")
        `when`(phaseDocuments.enabled()).thenReturn(true)
        val task = task(DeliveryPhase.IMPLEMENT)
        task.repoTargets.first().prUrl = "https://github.com/org/backend/pull/1"
        task.repoTargets.add(DeliveryRepoTarget(taskId = task.id!!, repo = "accounting", branch = "CRUISE-1-s"))
        `when`(workspaceManager.sessionDir("accounting", "CRUISE-1-s")).thenReturn(worktree)

        assertThat(deliveryLifecycleService.implementWorkComplete(task)).isTrue()
        verify(documentStore, Mockito.never()).read(anyString(), anyString(), anyString())
    }

    /** A task with one repo target, built the way the other delivery tests build one. */
    private fun task(phase: DeliveryPhase): DeliveryTask {
        val task = DeliveryTask(issueKey = "CRUISE-1", summary = "s", phase = phase)
        val id = BaseEntity::class.java.getDeclaredField("id")
        id.isAccessible = true
        id.set(task, UUID.randomUUID())
        task.phases = "RESEARCH,DESIGN,PLAN,IMPLEMENT,REVIEW"
        task.repoTargets.add(DeliveryRepoTarget(taskId = task.id!!, repo = "backend", branch = "CRUISE-1-s"))
        return task
    }
}
