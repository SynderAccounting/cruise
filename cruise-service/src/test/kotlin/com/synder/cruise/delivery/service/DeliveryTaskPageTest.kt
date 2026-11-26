package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.docs.DocumentStorageTargets
import com.synder.cruise.delivery.docs.PhaseDocumentStore
import com.synder.cruise.delivery.docs.PhaseDocumentWorkspace
import com.synder.cruise.delivery.domain.DeliveryPhase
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
import java.time.Instant
import java.util.Optional
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.domain.Specification

// Kotlin-safe matchers: ArgumentMatchers.any() returns null, which a non-null parameter type rejects.
@Suppress("UNCHECKED_CAST")
private fun anySpec(): Specification<DeliveryTask> =
    (ArgumentMatchers.any(Specification::class.java) as? Specification<DeliveryTask>) ?: Specification { _, _, _ -> null }

private fun anyPageable(): Pageable = ArgumentMatchers.any(Pageable::class.java) ?: Pageable.unpaged()

/** Paging happens in SQL, so what matters is the page request the service builds and the envelope it returns. */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DeliveryTaskPageTest {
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

    private lateinit var deliveryService: DeliveryService

    private fun task(key: String): DeliveryTask {
        val t = DeliveryTask(issueKey = key, phase = DeliveryPhase.RESEARCH, phaseStatus = PhaseStatus.PENDING)
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(t, UUID.randomUUID())
        return t
    }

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
    }

    private fun stubPage(
        items: List<DeliveryTask>,
        total: Long,
    ) {
        `when`(repository.findAll(anySpec(), anyPageable())).thenAnswer { inv ->
            PageImpl(items, inv.getArgument(1) as Pageable, total)
        }
    }

    private fun capturedPageable(): Pageable {
        val captor = ArgumentCaptor.forClass(Pageable::class.java)
        verify(repository).findAll(anySpec(), captor.capture() ?: Pageable.unpaged())
        return captor.value
    }

    @Test
    fun `the envelope reports the totals the caller needs to page`() {
        stubPage(listOf(task("ACME-1"), task("ACME-2")), total = 25)

        val result = deliveryService.page(DeliveryTaskQuery(), page = 1, size = 10)

        assertEquals(2, result.items.size)
        assertEquals(25, result.totalElements)
        assertEquals(3, result.totalPages)
        assertEquals(1, result.page)
    }

    /** Ordering lives in DeliveryTaskSpecs (enum columns need a CASE); a sorted pageable would override it. */
    @Test
    fun `the pageable carries no sort of its own`() {
        stubPage(emptyList(), total = 0)

        deliveryService.page(DeliveryTaskQuery(), page = 0, size = 10)

        assertEquals(true, capturedPageable().sort.isUnsorted)
    }

    @Test
    fun `a sort key parses case-insensitively and an unknown one falls back to CREATED`() {
        assertEquals(DeliverySortKey.ASSIGNEE, DeliverySortKey.from("assignee"))
        assertEquals(DeliverySortKey.PHASE, DeliverySortKey.from("Phase"))
        assertEquals(DeliverySortKey.STATUS, DeliverySortKey.from("STATUS"))
        assertEquals(DeliverySortKey.CREATED, DeliverySortKey.from("drop table tasks"))
        assertEquals(DeliverySortKey.CREATED, DeliverySortKey.from(null))
    }

    @Test
    fun `a negative page and an absurd size cannot reach the database`() {
        stubPage(emptyList(), total = 0)

        deliveryService.page(DeliveryTaskQuery(), page = -3, size = 5000)

        val pageable = capturedPageable()
        assertEquals(0, pageable.pageNumber)
        assertEquals(200, pageable.pageSize, "size is capped so one request cannot pull the whole table")
    }

    @Test
    fun `size zero falls back to a page of one rather than dividing by zero`() {
        stubPage(emptyList(), total = 0)

        deliveryService.page(DeliveryTaskQuery(), page = 0, size = 0)

        assertEquals(1, capturedPageable().pageSize)
    }

    /** RUNNING alone cannot tell a start still being prepared from a session that runs: the card shows "Preparing…". */
    @Test
    fun `a task whose start is being prepared says since when`() {
        val accepted = Instant.parse("2026-10-03T09:14:00Z")
        val preparing = task("ACME-7").apply { phaseStatus = PhaseStatus.RUNNING }.apply { startRequestedAt = accepted }
        val running = task("ACME-8").apply { phaseStatus = PhaseStatus.RUNNING }
        `when`(repository.findById(preparing.id!!)).thenReturn(Optional.of(preparing))
        `when`(repository.findById(running.id!!)).thenReturn(Optional.of(running))

        assertEquals(accepted, deliveryService.getById(preparing.id!!).preparingSince)
        assertNull(deliveryService.getById(running.id!!).preparingSince)
    }
}
