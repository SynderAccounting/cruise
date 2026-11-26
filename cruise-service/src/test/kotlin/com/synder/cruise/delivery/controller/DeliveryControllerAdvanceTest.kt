package com.synder.cruise.delivery.controller

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.JiraHandoverSettings
import com.synder.cruise.delivery.dto.DeliveryTaskResponse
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
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import org.springframework.security.core.userdetails.User

/**
 * `/advance` is the only place a person's identity reaches [DeliveryService]: revert the line passing it and every other
 * test stays green, while nothing is ever posted on GitHub and every human REVIEW hand-over is logged as the autopilot's
 * (review I1). Built by hand, the way [DeliveryControllerEnginesTest] is — this one on the controller alone, with
 * [DeliveryService] mocked, so the argument the controller passes is the whole of what is being proven.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DeliveryControllerAdvanceTest {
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

    @Mock lateinit var response: DeliveryTaskResponse

    private lateinit var controller: DeliveryController

    private val taskId = UUID.randomUUID()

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
    }

    private fun user(email: String) = User(email, "", emptyList())

    @Test
    fun `advancePhase passes the signed-in user's username as approvedBy`() {
        `when`(
            deliveryService.advancePhase(taskId, autoStart = false, approvedBy = "dan@acme.example"),
        ).thenReturn(response)

        val result = controller.advancePhase(taskId, autoStart = false, user("dan@acme.example"))

        assertEquals(200, result.statusCode.value())
        assertEquals(response, result.body)
        Mockito.verify(deliveryService).advancePhase(taskId, autoStart = false, approvedBy = "dan@acme.example")
    }

    @Test
    fun `advancePhase with autoStart still names the signed-in user as approvedBy`() {
        `when`(
            deliveryService.advancePhase(taskId, autoStart = true, approvedBy = "lea@acme.example"),
        ).thenReturn(response)

        controller.advancePhase(taskId, autoStart = true, user("lea@acme.example"))

        Mockito.verify(deliveryService).advancePhase(taskId, autoStart = true, approvedBy = "lea@acme.example")
    }
}
