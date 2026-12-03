package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.docs.DocumentStorageTargets
import com.synder.cruise.delivery.docs.PhaseDocumentStore
import com.synder.cruise.delivery.docs.PhaseDocumentWorkspace
import com.synder.cruise.delivery.domain.DeliveryPhase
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
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.sources.canonicalSourceSettings
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DeliveryServicePrefixTest {
    @Mock
    lateinit var repository: DeliveryTaskRepository

    private val taskLog by lazy { taskLogSpy(repository) }

    @Mock
    lateinit var jiraClient: JiraClient

    @Mock
    lateinit var agentSessionManager: AgentSessionManager

    @Mock
    lateinit var gitHubClient: GitHubClient

    @Mock
    lateinit var deliveryLifecycleService: DeliveryLifecycleService

    @Mock
    lateinit var deliverySettingsResolver: DeliverySettingsResolver

    @Mock
    lateinit var phasesResolver: DeliveryPhasesResolver

    @Mock
    lateinit var workspaceManager: SessionWorkspaceManager

    @Mock
    lateinit var repoTargetRepository: DeliveryRepoTargetRepository

    @Mock
    lateinit var qaDeployService: QaDeployService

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
        `when`(phasesResolver.phasesFor(ArgumentMatchers.any(String::class.java), ArgumentMatchers.anyList() ?: emptyList())).thenReturn(
            DeliveryPhase.entries.filter { it != DeliveryPhase.DONE },
        )
    }

    @Test
    fun `createFromJira reads JIRA_PROJECT_KEY from resolver for prefix check`() {
        val issueKey = "ABC-1"
        `when`(deliverySettingsResolver.jiraProjectKey()).thenReturn("ABC")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.BRANCH_AI_MARKER, "AI")).thenReturn("AI")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("acme-org")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("backend")
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.BRANCH_SLUG_MAX, 40)).thenReturn(40)
        `when`(repository.existsByIssueKey(issueKey)).thenReturn(false)
        `when`(jiraClient.getIssue(issueKey)).thenReturn(minimalIssue(issueKey))
        `when`(repository.save(ArgumentMatchers.any(DeliveryTask::class.java))).thenAnswer { invocation ->
            val task = invocation.arguments[0] as DeliveryTask
            if (task.id == null) {
                val idField = BaseEntity::class.java.getDeclaredField("id")
                idField.isAccessible = true
                idField.set(task, UUID.randomUUID())
            }
            task
        }

        deliveryService.createFromJira(issueKey, startedBy = "test")

        // The resolver must have been consulted for the project key during prefix check
        verify(deliverySettingsResolver).jiraProjectKey()
    }

    @Test
    fun `createFromJira with non-matching prefix still proceeds past prefix check when key is warn-only`() {
        // With JIRA_PROJECT_KEY="ABC", using "ACME-1" triggers a warn log but does NOT throw.
        val issueKey = "ACME-1"
        `when`(deliverySettingsResolver.jiraProjectKey()).thenReturn("ABC")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.BRANCH_AI_MARKER, "AI")).thenReturn("AI")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("acme-org")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("backend")
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.BRANCH_SLUG_MAX, 40)).thenReturn(40)
        `when`(repository.existsByIssueKey(issueKey)).thenReturn(false)
        `when`(jiraClient.getIssue(issueKey)).thenReturn(minimalIssue(issueKey))
        `when`(repository.save(ArgumentMatchers.any(DeliveryTask::class.java))).thenAnswer { invocation ->
            val task = invocation.arguments[0] as DeliveryTask
            if (task.id == null) {
                val idField = BaseEntity::class.java.getDeclaredField("id")
                idField.isAccessible = true
                idField.set(task, UUID.randomUUID())
            }
            task
        }

        // Should complete without throwing — prefix mismatch is warn-only
        deliveryService.createFromJira(issueKey, startedBy = "test")

        // Resolver was consulted for the project key
        verify(deliverySettingsResolver).jiraProjectKey()
    }

    @Test
    fun `createFromJira keeps the key Jira answers with, not the one typed`() {
        val saved = stubTaskCreation()
        `when`(repository.existsByIssueKey(ArgumentMatchers.anyString())).thenReturn(false)
        // Jira takes a key in any case, and answers with the issue's own.
        `when`(jiraClient.getIssue("acme-12")).thenReturn(minimalIssue("ACME-12").copy(affectedProjects = listOf("backend")))

        val response = deliveryService.createFromJira("acme-12", startedBy = "test")

        assertEquals("ACME-12", response.issueKey)
        assertEquals(listOf("ACME-12"), saved.map { it.issueKey })
        assertEquals(listOf("ACME-12-AI-test-issue"), saved.single().repoTargets.map { it.branch })
    }

    @Test
    fun `createFromJira refuses a key typed in another case when Jira's key has its task already`() {
        val saved = stubTaskCreation()
        `when`(repository.existsByIssueKey("acme-12")).thenReturn(false)
        `when`(repository.existsByIssueKey("ACME-12")).thenReturn(true)
        `when`(jiraClient.getIssue("acme-12")).thenReturn(minimalIssue("ACME-12"))

        val refused = assertThrows(IllegalArgumentException::class.java) { deliveryService.createFromJira("acme-12", startedBy = "test") }

        assertEquals("Task for ACME-12 already exists", refused.message)
        assertEquals(emptyList<DeliveryTask>(), saved)
    }

    /** The settings a task's creation reads, and a save that gives the task an id; answers what was saved. */
    private fun stubTaskCreation(): List<DeliveryTask> {
        val saved = mutableListOf<DeliveryTask>()
        `when`(deliverySettingsResolver.jiraProjectKey()).thenReturn("ACME")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.BRANCH_AI_MARKER, "AI")).thenReturn("AI")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("acme-org")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("backend")
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.BRANCH_SLUG_MAX, 40)).thenReturn(40)
        `when`(repository.save(ArgumentMatchers.any(DeliveryTask::class.java))).thenAnswer { invocation ->
            val task = invocation.arguments[0] as DeliveryTask
            if (task.id == null) {
                val idField = BaseEntity::class.java.getDeclaredField("id")
                idField.isAccessible = true
                idField.set(task, UUID.randomUUID())
            }
            saved += task
            task
        }
        return saved
    }

    private fun minimalIssue(key: String) =
        JiraIssue(
            key = key,
            summary = "Test issue",
            status = "Ready for Dev",
            issueType = "Task",
            assignee = null,
            qaUsers = emptyList(),
            score = null,
            flagged = false,
            flagComment = null,
            parentKey = null,
            fixVersions = emptyList(),
            migrationConfigChanges = null,
            subtasks = emptyList(),
            timeSpentSeconds = null,
            aggregateTimeSpentSeconds = null,
            affectedProducts = emptyList(),
            affectedProjects = emptyList(),
            customFields = emptyMap(),
        )
}
