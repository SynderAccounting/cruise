package com.synder.cruise.delivery.controller

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.JiraHandoverSettings
import com.synder.cruise.delivery.dto.TaskBugResponse
import com.synder.cruise.delivery.engine.AgentEngineRegistry
import com.synder.cruise.delivery.engine.service.OrgClaudeSubscriptionService
import com.synder.cruise.delivery.external.service.PhaseExecutorPolicyService
import com.synder.cruise.delivery.github.service.SourceSyncService
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.service.DeliveryQaBugfixService
import com.synder.cruise.delivery.service.DeliveryQueueService
import com.synder.cruise.delivery.service.DeliveryRepoInitService
import com.synder.cruise.delivery.service.DeliveryRepoRefreshService
import com.synder.cruise.delivery.service.DeliveryService
import com.synder.cruise.delivery.service.FullReworkService
import com.synder.cruise.delivery.service.GitHubMemberCatalog
import com.synder.cruise.delivery.service.JiraLabelCatalog
import com.synder.cruise.delivery.service.PrReviewMonitorService
import com.synder.cruise.delivery.service.QaCommentReworkService
import com.synder.cruise.delivery.service.QaDeployService
import com.synder.cruise.delivery.service.QaFeature
import com.synder.cruise.delivery.service.TaskActionGuard
import com.synder.cruise.delivery.service.TaskLogArchiveService
import com.synder.cruise.integration.jira.JiraClient
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DeliveryControllerJiraStatusesTest {
    @Mock lateinit var deliveryService: DeliveryService

    @Mock lateinit var deliveryQueueService: DeliveryQueueService

    @Mock lateinit var jiraClient: JiraClient

    @Mock lateinit var settingsResolver: DeliverySettingsResolver

    @Mock lateinit var deliveryRepoInitService: DeliveryRepoInitService

    @Mock lateinit var deliveryQaBugfixService: DeliveryQaBugfixService

    @Mock lateinit var fullReworkService: FullReworkService

    @Mock lateinit var qaDeployService: QaDeployService

    @Mock lateinit var qaCommentReworkService: QaCommentReworkService

    @Mock lateinit var agentEngineRegistry: AgentEngineRegistry

    @Mock lateinit var deliveryRepoRefreshService: DeliveryRepoRefreshService

    @Mock lateinit var prReviewMonitorService: PrReviewMonitorService

    @Mock lateinit var jiraLabelCatalog: JiraLabelCatalog

    @Mock lateinit var gitHubMemberCatalog: GitHubMemberCatalog

    private lateinit var controller: DeliveryController

    @BeforeEach
    fun setUp() {
        controller =
            DeliveryController(
                deliveryService,
                deliveryQueueService,
                jiraClient,
                settingsResolver,
                deliveryRepoInitService,
                deliveryQaBugfixService,
                fullReworkService,
                qaDeployService,
                qaCommentReworkService,
                agentEngineRegistry,
                deliveryRepoRefreshService,
                // Unused by these tests, but a mocked policy returning null would NPE if it ever were.
                PhaseExecutorPolicyService(
                    Mockito.mock(DeliverySettingsResolver::class.java),
                    Mockito.mock(DeliveryAgentRepository::class.java),
                ),
                prReviewMonitorService,
                jiraLabelCatalog,
                gitHubMemberCatalog,
                Mockito.mock(TaskLogArchiveService::class.java),
                JiraHandoverSettings(
                    Mockito.mock(DeliverySettingsResolver::class.java),
                ),
                Mockito.mock(QaFeature::class.java),
                Mockito.mock(OrgClaudeSubscriptionService::class.java),
                Mockito.mock(SourceSyncService::class.java),
                Mockito.mock(TaskActionGuard::class.java),
            )
        `when`(settingsResolver.jiraProjectKey()).thenReturn("ACME")
    }

    @Test
    fun `jiraStatuses returns the project statuses`() {
        `when`(jiraClient.projectStatuses("ACME")).thenReturn(listOf("In Progress", "Done"))

        val result = controller.jiraStatuses(null)

        assertEquals(200, result.statusCode.value())
        assertEquals(listOf("In Progress", "Done"), result.body)
    }

    /** The key a settings page has just picked, before it is saved: its statuses, not the saved key's. */
    @Test
    fun `jiraStatuses lists the statuses of the key the page names`() {
        `when`(jiraClient.projectStatuses("NEW")).thenReturn(listOf("Open"))

        assertEquals(listOf("Open"), controller.jiraStatuses(" NEW ").body)
    }

    /** Why Jira did not list them goes to the page, which shows it under its pickers — never an empty list that says nothing. */
    @Test
    fun `jiraStatuses lets Jira's refusal out with its reason`() {
        val why = "Jira has no project ACME that its account can see: pick one of the projects it lists, or check the key."
        `when`(jiraClient.projectStatuses("ACME")).thenThrow(IllegalStateException(why))

        val refused = assertThrows<IllegalStateException> { controller.jiraStatuses(null) }

        assertEquals(why, refused.message)
    }

    @Test
    fun `jiraStatuses refuses what is not a project key and asks Jira nothing`() {
        val refused = assertThrows<IllegalArgumentException> { controller.jiraStatuses("ACME/../myself") }

        assertTrue(refused.message!!.contains("is not a Jira project key"))
        verifyNoInteractions(jiraClient)
    }

    @Test
    fun `jiraIssueTypes returns the types`() {
        `when`(jiraClient.getProjectIssueTypes("ACME")).thenReturn(listOf("Bug", "Task"))

        val result = controller.jiraIssueTypes()

        assertEquals(200, result.statusCode.value())
        assertEquals(listOf("Bug", "Task"), result.body)
    }

    @Test
    fun `jiraIssueTypes returns empty on failure`() {
        `when`(jiraClient.getProjectIssueTypes("ACME")).thenThrow(RuntimeException("jira down"))

        val result = controller.jiraIssueTypes()

        assertEquals(200, result.statusCode.value())
        assertEquals(emptyList<String>(), result.body)
    }

    @Test
    fun `taskBugs returns the list`() {
        val id = UUID.randomUUID()
        val bugs = listOf(TaskBugResponse("ACME-101", "Login broken", "Open", "Bug", null, null))
        `when`(deliveryService.acceptanceBugs(id)).thenReturn(bugs)

        val result = controller.taskBugs(id)

        assertEquals(200, result.statusCode.value())
        assertEquals(1, result.body?.size)
        assertEquals("ACME-101", result.body?.get(0)?.key)
        assertEquals("Bug", result.body?.get(0)?.issueType)
    }

    @Test
    fun `taskBugs returns empty on failure`() {
        val id = UUID.randomUUID()
        `when`(deliveryService.acceptanceBugs(id)).thenThrow(RuntimeException("jira down"))

        val result = controller.taskBugs(id)

        assertEquals(200, result.statusCode.value())
        assertEquals(emptyList<TaskBugResponse>(), result.body)
    }
}
