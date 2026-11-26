package com.synder.cruise.delivery.controller

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.JiraHandoverSettings
import com.synder.cruise.delivery.dto.RepoAgentsFileResponse
import com.synder.cruise.delivery.dto.RepoInitStatusResponse
import com.synder.cruise.delivery.dto.RepoState
import com.synder.cruise.delivery.dto.RepoStatus
import com.synder.cruise.delivery.engine.AgentEngineRegistry
import com.synder.cruise.delivery.engine.ClaudeSubscriptions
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
import com.synder.cruise.delivery.service.LocalSessionRefused
import com.synder.cruise.delivery.service.PrReviewMonitorService
import com.synder.cruise.delivery.service.QaCommentReworkService
import com.synder.cruise.delivery.service.QaDeployService
import com.synder.cruise.delivery.service.QaFeature
import com.synder.cruise.delivery.service.TaskActionGuard
import com.synder.cruise.delivery.service.TaskLogArchiveService
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.shared.controller.ErrorHandlingControllerAdvice
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import org.springframework.security.core.userdetails.User

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DeliveryControllerRepoInitTest {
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
    }

    private fun user(email: String) = User(email, "", emptyList())

    @Test
    fun `reposStatus returns the service status`() {
        val resp = RepoInitStatusResponse("/tmp/repos", false, listOf(RepoStatus("backend", RepoState.MISSING, "/tmp/repos/backend")))
        `when`(deliveryRepoInitService.status()).thenReturn(resp)

        val result = controller.reposStatus()

        assertEquals(200, result.statusCode.value())
        assertEquals(resp, result.body)
    }

    @Test
    fun `initRepos returns 202 and starts init for the current user`() {
        val result = controller.initRepos(user("u@e.com"))

        assertEquals(202, result.statusCode.value())
        Mockito.verify(deliveryRepoInitService).startInit("u@e.com")
    }

    /** A refusal leaves the controller as it is, and the advice answers it as every refusal: 409, the sentence as `message`. */
    @Test
    fun `initRepos refused is a 409 whose message is the reason`() {
        Mockito.doThrow(IllegalStateException("already")).`when`(deliveryRepoInitService).startInit(ArgumentMatchers.anyString())

        val refused = assertThrows(IllegalStateException::class.java) { controller.initRepos(user("u@e.com")) }

        val answer = ErrorHandlingControllerAdvice().handleIllegalState(refused)
        assertEquals(409, answer.statusCode.value())
        assertEquals("already", answer.body?.message)
    }

    @Test
    fun `the agents file is answered with its content`() {
        `when`(deliveryRepoInitService.isTargetRepo("backend")).thenReturn(true)
        `when`(deliveryRepoInitService.agentsFileContentOrNull("backend"))
            .thenReturn(RepoAgentsFileResponse("backend", "AGENTS.md", "generated", "# hi"))

        val result = controller.getRepoAgentsFile("backend")

        assertEquals(200, result.statusCode.value())
        assertEquals("# hi", result.body?.content)
        assertEquals("AGENTS.md", result.body?.fileName)
    }

    @Test
    fun `the agents file is a 404 when the clone has none`() {
        `when`(deliveryRepoInitService.isTargetRepo("backend")).thenReturn(true)
        `when`(deliveryRepoInitService.agentsFileContentOrNull("backend")).thenReturn(null)

        assertEquals(404, controller.getRepoAgentsFile("backend").statusCode.value())
    }

    @Test
    fun `the agents file is a 404 for an unknown repo`() {
        `when`(deliveryRepoInitService.isTargetRepo("../etc")).thenReturn(false)
        assertEquals(404, controller.getRepoAgentsFile("../etc").statusCode.value())
    }

    /** The download carries the name the file has in the clone: a repository that commits CLAUDE.md is offered CLAUDE.md. */
    @Test
    fun `the download is an attachment named after the repository and the file`() {
        `when`(deliveryRepoInitService.isTargetRepo("backend")).thenReturn(true)
        `when`(deliveryRepoInitService.agentsFileContentOrNull("backend"))
            .thenReturn(RepoAgentsFileResponse("backend", "AGENTS.md", "generated", "# hi"))
        `when`(deliveryRepoInitService.isTargetRepo("core")).thenReturn(true)
        `when`(deliveryRepoInitService.agentsFileContentOrNull("core"))
            .thenReturn(RepoAgentsFileResponse("core", "CLAUDE.md", "committed", "# hi"))

        val result = controller.downloadRepoAgentsFile("backend")

        assertEquals(200, result.statusCode.value())
        assertTrue(result.headers.getFirst("Content-Disposition")!!.contains("backend-AGENTS.md"))
        assertTrue(
            controller
                .downloadRepoAgentsFile("core")
                .headers
                .getFirst("Content-Disposition")!!
                .contains("core-CLAUDE.md"),
        )
    }

    @Test
    fun `generating the agents file is a 202 that names the engine writing it`() {
        `when`(deliveryRepoInitService.isTargetRepo("backend")).thenReturn(true)
        `when`(deliveryRepoInitService.isRepoPresent("backend")).thenReturn(true)
        `when`(deliveryRepoInitService.startAgentsFile("backend")).thenReturn("Gemini")

        val result = controller.generateRepoAgentsFile("backend")

        assertEquals(202, result.statusCode.value())
        assertEquals("Gemini", result.body?.get("engine"))
        assertEquals("Gemini is writing AGENTS.md", result.body?.get("message"))
    }

    @Test
    fun `generating it for a repo not cloned yet is a 400 that says to initialize first`() {
        `when`(deliveryRepoInitService.isTargetRepo("backend")).thenReturn(true)
        `when`(deliveryRepoInitService.isRepoPresent("backend")).thenReturn(false)

        val refused = assertThrows(IllegalArgumentException::class.java) { controller.generateRepoAgentsFile("backend") }

        val answer = ErrorHandlingControllerAdvice().handleIllegalArgument(refused)
        assertEquals(400, answer.statusCode.value())
        assertTrue(answer.body!!.message.endsWith(" is not cloned on this server yet — run Initialize repositories first"))
        Mockito.verify(deliveryRepoInitService, Mockito.never()).startAgentsFile(ArgumentMatchers.anyString())
    }

    /** No engine connected, a paused credential, a generation already running, a committed file: the reason reaches the page as `message`. */
    @Test
    fun `a refused generation is a 409 whose message is the reason`() {
        `when`(deliveryRepoInitService.isTargetRepo("backend")).thenReturn(true)
        `when`(deliveryRepoInitService.isRepoPresent("backend")).thenReturn(true)
        Mockito.doThrow(LocalSessionRefused(ClaudeSubscriptions.REQUIRED)).`when`(deliveryRepoInitService).startAgentsFile("backend")

        val refused = assertThrows(IllegalStateException::class.java) { controller.generateRepoAgentsFile("backend") }

        val answer = ErrorHandlingControllerAdvice().handleIllegalState(refused)
        assertEquals(409, answer.statusCode.value())
        assertEquals(ClaudeSubscriptions.REQUIRED, answer.body?.message)
    }

    @Test
    fun `generating it is a 404 for an unknown repo`() {
        `when`(deliveryRepoInitService.isTargetRepo("../etc")).thenReturn(false)
        assertEquals(404, controller.generateRepoAgentsFile("../etc").statusCode.value())
    }
}
