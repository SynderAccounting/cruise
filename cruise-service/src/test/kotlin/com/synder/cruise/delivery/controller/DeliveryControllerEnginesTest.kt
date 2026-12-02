package com.synder.cruise.delivery.controller

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.JiraHandoverSettings
import com.synder.cruise.delivery.engine.AgentEngineRegistry
import com.synder.cruise.delivery.engine.ClaudeEngine
import com.synder.cruise.delivery.engine.CodexEngine
import com.synder.cruise.delivery.engine.EngineId
import com.synder.cruise.delivery.engine.EngineModels
import com.synder.cruise.delivery.engine.GeminiEngine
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
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import org.springframework.test.util.ReflectionTestUtils

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DeliveryControllerEnginesTest {
    @Mock lateinit var deliveryService: DeliveryService

    @Mock lateinit var deliveryQueueService: DeliveryQueueService

    @Mock lateinit var jiraClient: JiraClient

    @Mock lateinit var settingsResolver: DeliverySettingsResolver

    @Mock lateinit var deliveryRepoInitService: DeliveryRepoInitService

    @Mock lateinit var deliveryQaBugfixService: DeliveryQaBugfixService

    @Mock lateinit var fullReworkService: FullReworkService

    @Mock lateinit var qaDeployService: QaDeployService

    @Mock lateinit var qaCommentReworkService: QaCommentReworkService

    @Mock lateinit var deliveryRepoRefreshService: DeliveryRepoRefreshService

    @Mock lateinit var prReviewMonitorService: PrReviewMonitorService

    @Mock lateinit var jiraLabelCatalog: JiraLabelCatalog

    @Mock lateinit var gitHubMemberCatalog: GitHubMemberCatalog

    private lateinit var controller: DeliveryController

    @BeforeEach
    fun setUp() {
        val registry =
            AgentEngineRegistry(listOf(ClaudeEngine({}) { "claude" }, CodexEngine { "codex" }, GeminiEngine { "gemini" }))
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
                registry,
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

    @Test
    fun `engines returns all registered engines with models and auth`() {
        val engines = controller.getEngines().body!!
        assertEquals(setOf(EngineId.CLAUDE.id, EngineId.CODEX.id, EngineId.GEMINI.id), engines.map { it.id }.toSet())
        val claude = engines.first { it.id == EngineId.CLAUDE.id }
        assertTrue(claude.models.isEmpty(), "no name is offered where nothing reads the platform's settings: no engine carries any")
        assertEquals(listOf("SUBSCRIPTION", "API_KEY"), claude.supportedAuth, "Claude runs by its subscription or an API key")
        assertEquals("SUBSCRIPTION", claude.defaultAuth, "a project that names no method stays on the subscription")
        val codex = engines.first { it.id == EngineId.CODEX.id }
        assertTrue(codex.supportedAuth.contains("API_KEY"), "Codex supports API key")
        assertEquals("API_KEY", codex.defaultAuth)
    }

    /** The names come from the platform's settings, each engine's own: the code carries none. */
    @Test
    fun `engines list the model names the platform's settings hold for each`() {
        val platform = mock(DeliverySettingsResolver::class.java)
        `when`(platform.getList(DeliverySettingKeys.GEMINI_MODELS, emptyList())).thenReturn(listOf("model-a", "model-b"))
        `when`(platform.getList(DeliverySettingKeys.CODEX_MODELS, emptyList())).thenReturn(listOf("model-c"))
        ReflectionTestUtils.setField(controller, "engineModels", EngineModels(platform))

        val engines = controller.getEngines().body!!

        assertEquals(listOf("model-a", "model-b"), engines.first { it.id == EngineId.GEMINI.id }.models)
        assertEquals(listOf("model-c"), engines.first { it.id == EngineId.CODEX.id }.models)
        assertEquals(emptyList<String>(), engines.first { it.id == EngineId.CLAUDE.id }.models, "nothing set for it: nothing offered")
    }
}
