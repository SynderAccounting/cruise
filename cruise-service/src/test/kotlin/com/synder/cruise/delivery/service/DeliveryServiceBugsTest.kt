package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.docs.DocumentStorageTargets
import com.synder.cruise.delivery.docs.PhaseDocumentStore
import com.synder.cruise.delivery.docs.PhaseDocumentWorkspace
import com.synder.cruise.delivery.domain.DeliveryTask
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
import com.synder.cruise.integration.jira.JiraIssue
import com.synder.cruise.integration.jira.JiraSearchResult
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.sources.canonicalSourceSettings
import java.util.Optional
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DeliveryServiceBugsTest {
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
                RepoTargetTeardownService(gitHubClient, workspaceManager, GitExecutor(), deliverySettingsResolver),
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
    }

    private fun jiraIssue(
        key: String,
        type: String,
        summary: String,
        status: String,
        assignee: String?,
    ) = JiraIssue(
        key = key,
        summary = summary,
        status = status,
        issueType = type,
        assignee = assignee,
        qaUsers = emptyList(),
        score = null,
        flagged = false,
        flagComment = null,
        parentKey = "ACME-100",
        fixVersions = emptyList(),
        migrationConfigChanges = null,
        subtasks = emptyList(),
        timeSpentSeconds = null,
        aggregateTimeSpentSeconds = null,
        affectedProducts = emptyList(),
        affectedProjects = emptyList(),
        customFields = emptyMap(),
    )

    @Test
    fun `isAcceptanceBug matches Bug and Acceptance Bug case-insensitively`() {
        assertTrue(DeliveryService.isAcceptanceBug("Bug"))
        assertTrue(DeliveryService.isAcceptanceBug("Acceptance Bug"))
        assertTrue(DeliveryService.isAcceptanceBug("bug"))
        assertTrue(DeliveryService.isAcceptanceBug("ACCEPTANCE BUG"))
        assertTrue(DeliveryService.isAcceptanceBug(" Bug "))
        assertFalse(DeliveryService.isAcceptanceBug("Task"))
        assertFalse(DeliveryService.isAcceptanceBug("Story"))
        assertFalse(DeliveryService.isAcceptanceBug(""))
    }

    @Test
    fun `acceptanceBugs returns only Bug and Acceptance Bug subtasks, mapped`() {
        val id = UUID.randomUUID()
        val task = DeliveryTask(issueKey = "ACME-100")
        val f = BaseEntity::class.java.getDeclaredField("id")
        f.isAccessible = true
        f.set(task, id)
        `when`(repository.findById(id)).thenReturn(Optional.of(task))
        `when`(jiraClient.searchIssues(anyString(), anyInt())).thenReturn(
            JiraSearchResult(
                issues =
                    listOf(
                        jiraIssue("ACME-101", "Bug", "Login broken", "Open", "alice"),
                        jiraIssue("ACME-102", "Acceptance Bug", "Edge case", "In Progress", null),
                        jiraIssue("ACME-103", "Task", "Some task", "Open", "bob"),
                    ),
                total = 3,
            ),
        )

        val bugs = deliveryService.acceptanceBugs(id)

        assertEquals(listOf("ACME-101", "ACME-102"), bugs.map { it.key })
        assertEquals("Bug", bugs[0].issueType)
        assertEquals("Login broken", bugs[0].summary)
        assertEquals("Open", bugs[0].status)
        assertEquals("alice", bugs[0].assignee)
        assertNull(bugs[1].assignee)
    }
}
