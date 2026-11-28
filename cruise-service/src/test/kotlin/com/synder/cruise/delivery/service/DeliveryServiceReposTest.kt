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
import java.util.Optional
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

@Suppress("UNCHECKED_CAST")
private fun <T> anyOfType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

/** Kotlin-safe wrapper: ArgumentMatchers.eq() returns null in Java interop but Mockito intercepts the call. */
private fun eqStr(value: String): String = ArgumentMatchers.eq(value) ?: value

/** Replacing a task's repo targets: what gets added, what gets torn down, and what is refused. */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DeliveryServiceReposTest {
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

    @Mock lateinit var qaDeployService: QaDeployService

    @Mock lateinit var repoTargetTeardownService: RepoTargetTeardownService

    private lateinit var deliveryService: DeliveryService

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
                Mockito.mock(PhaseDocumentStore::class.java),
                Mockito.mock(DocumentStorageTargets::class.java),
                PhaseTimeline(taskWriter(repository), taskLog),
                taskLog,
                taskWriter(repository),
                startsInPlace(agentSessionManager),
                Mockito.mock(JiraHandoverService::class.java),
            )
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("backend")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.BRANCH_AI_MARKER, "AI")).thenReturn("AI")
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.BRANCH_SLUG_MAX, 40)).thenReturn(40)
        `when`(deliverySettingsResolver.getList(ArgumentMatchers.anyString(), ArgumentMatchers.anyList()))
            .thenReturn(listOf("backend", "web", "listener"))
        `when`(repository.save(anyOfType(DeliveryTask::class.java))).thenAnswer { it.arguments[0] }
        `when`(
            repoTargetTeardownService.teardown(
                ArgumentMatchers.anyString(),
                ArgumentMatchers.anyString(),
                ArgumentMatchers.any(),
                ArgumentMatchers.anyBoolean(),
            ),
        ).thenReturn(emptyList())
    }

    private fun task(
        vararg repos: String,
        phase: DeliveryPhase = DeliveryPhase.IMPLEMENT,
        status: PhaseStatus = PhaseStatus.WAITING_APPROVAL,
    ): DeliveryTask {
        val t =
            DeliveryTask(
                issueKey = "ACME-7",
                summary = "Fix the thing",
                phases = "RESEARCH,IMPLEMENT,REVIEW",
                phase = phase,
                phaseStatus = status,
            )
        val idField =
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
        idField.set(t, UUID.randomUUID())
        repos.forEach { repo ->
            t.repoTargets.add(DeliveryRepoTarget(taskId = t.id!!, repo = repo, branch = "ACME-7-AI-fix-the-thing"))
        }
        `when`(repository.findById(t.id!!)).thenReturn(Optional.of(t))
        return t
    }

    @Test
    fun `replaces the list — adds the new repo and drops the old one`() {
        val t = task("listener")

        val response = deliveryService.setRepoTargets(t.id!!, listOf("backend", "web"))

        assertEquals(listOf("backend", "web"), response.repoTargets.map { it.repo })
        assertEquals(listOf("backend", "web"), t.repoTargets.map { it.repo }.sorted())
    }

    @Test
    fun `the task response carries each repository's PR Info`() {
        val t = task("backend")
        t.repoTargets.first().apply {
            prUrl = "https://github.com/Org/backend/pull/7"
            prState = "OPEN"
            prConflicts = true
            prUnresolvedThreads = 2
            prCiState = "FAILURE"
        }

        val info = deliveryService.getById(t.id!!).repoTargets.single()

        assertEquals("OPEN", info.prState)
        assertEquals(true, info.prConflicts)
        assertEquals(2, info.prUnresolvedThreads)
        assertEquals("FAILURE", info.prCiState)
    }

    @Test
    fun `a dropped repo is torn down and its row deleted`() {
        val t = task("backend", "web")
        val dropped = t.repoTargets.first { it.repo == "web" }
        dropped.prUrl = "https://github.com/Org/web/pull/42"
        dropped.branchCreated = true
        dropped.reviewMonitorActive = true

        deliveryService.setRepoTargets(t.id!!, listOf("backend"))

        verify(repoTargetTeardownService).teardown("web", "ACME-7-AI-fix-the-thing", "https://github.com/Org/web/pull/42", true)
        verify(repoTargetTeardownService, never()).teardown(
            eqStr("backend"),
            ArgumentMatchers.anyString(),
            ArgumentMatchers.any(),
            ArgumentMatchers.anyBoolean(),
        )
        verify(repoTargetRepository).deleteAll(listOf(dropped))
        // Silenced before the PR is closed so the review monitor can't touch it mid-teardown.
        assertEquals(false, dropped.reviewMonitorActive)
    }

    @Test
    fun `keeping every repo tears nothing down`() {
        val t = task("backend", "listener")

        deliveryService.setRepoTargets(t.id!!, listOf("listener", "backend"))

        verify(repoTargetTeardownService, never()).teardown(
            ArgumentMatchers.anyString(),
            ArgumentMatchers.anyString(),
            ArgumentMatchers.any(),
            ArgumentMatchers.anyBoolean(),
        )
        verify(repoTargetRepository, never()).deleteAll(ArgumentMatchers.anyList())
    }

    @Test
    fun `teardown warnings land in the task log`() {
        val t = task("backend", "listener")
        `when`(
            repoTargetTeardownService.teardown(
                ArgumentMatchers.anyString(),
                ArgumentMatchers.anyString(),
                ArgumentMatchers.any(),
                ArgumentMatchers.anyBoolean(),
            ),
        ).thenReturn(listOf("Could not close PR #42 in listener: boom"))

        deliveryService.setRepoTargets(t.id!!, listOf("backend"))

        assertTrue(taskLog.textAppendedTo(t).contains("Could not close PR #42 in listener: boom"))
    }

    @Test
    fun `currentRepoIndex follows its repo when an earlier one is dropped`() {
        // targetsSorted puts the primary repo first: [backend, listener, web] → index 2 is web.
        val t = task("backend", "listener", "web")
        t.currentRepoIndex = 2

        deliveryService.setRepoTargets(t.id!!, listOf("backend", "web"))

        assertEquals(listOf("backend", "web"), t.targetsSorted("backend").map { it.repo })
        assertEquals(1, t.currentRepoIndex, "still pointing at web")
    }

    @Test
    fun `currentRepoIndex resets when its own repo is dropped`() {
        val t = task("backend", "listener")
        t.currentRepoIndex = 1 // listener

        deliveryService.setRepoTargets(t.id!!, listOf("backend"))

        assertEquals(0, t.currentRepoIndex)
    }

    @Test
    fun `editing the repo set prunes the rework scope to what survives`() {
        val t = task("backend", "listener", "web")
        t.reworkRepos = "listener,web"
        t.currentRepoIndex = 1 // index 1 of the SCOPE is web

        deliveryService.setRepoTargets(t.id!!, listOf("backend", "web"))

        assertEquals("web", t.reworkRepos, "a dropped repository leaves the scope with it")
        assertEquals(0, t.currentRepoIndex, "still pointing at web, now index 0 of the scope")
    }

    @Test
    fun `dropping the only scoped repository clears the scope instead of silently widening the run`() {
        val t = task("backend", "listener")
        t.reworkRepos = "listener"

        deliveryService.setRepoTargets(t.id!!, listOf("backend"))

        assertNull(t.reworkRepos)
        assertEquals(0, t.currentRepoIndex)
    }

    @Test
    fun `an empty list is refused`() {
        val t = task("backend")

        assertThrows(IllegalArgumentException::class.java) { deliveryService.setRepoTargets(t.id!!, emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { deliveryService.setRepoTargets(t.id!!, listOf("  ")) }
        assertEquals(listOf("backend"), t.repoTargets.map { it.repo })
    }

    @Test
    fun `a repo outside target-repos is refused`() {
        val t = task("backend")

        val e = assertThrows(IllegalArgumentException::class.java) { deliveryService.setRepoTargets(t.id!!, listOf("backend", "nope")) }

        assertTrue(e.message!!.contains("nope"))
    }

    @Test
    fun `a repo already on the task survives leaving target-repos`() {
        val t = task("retired-repo") // no longer in delivery.target-repos

        val response = deliveryService.setRepoTargets(t.id!!, listOf("retired-repo", "backend"))

        assertEquals(listOf("backend", "retired-repo"), response.repoTargets.map { it.repo })
    }

    @Test
    fun `refused while a phase is running`() {
        val t = task("backend", status = PhaseStatus.RUNNING)

        assertThrows(IllegalStateException::class.java) { deliveryService.setRepoTargets(t.id!!, listOf("web")) }
    }

    @Test
    fun `refused once the task is done`() {
        val t = task("backend", phase = DeliveryPhase.DONE, status = PhaseStatus.COMPLETED)

        assertThrows(IllegalStateException::class.java) { deliveryService.setRepoTargets(t.id!!, listOf("web")) }
    }
}
