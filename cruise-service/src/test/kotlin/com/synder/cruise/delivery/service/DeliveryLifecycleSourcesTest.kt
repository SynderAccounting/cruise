package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.docs.DocumentStorageTargets
import com.synder.cruise.delivery.docs.PhaseDocumentStore
import com.synder.cruise.delivery.docs.PhaseDocumentWorkspace
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.repository.DeliveryInsightRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.sources.collector.service.SourceCollectorService
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito

/** A phase start tells the source collector, once per phase — on the first repository — and never waits for it. */
class DeliveryLifecycleSourcesTest {
    private val told = mutableListOf<DeliveryTask>()

    private val sourceCollectorService: SourceCollectorService =
        Mockito.mock(SourceCollectorService::class.java) { call ->
            if (call.method.name == "onPhaseStart") told += call.arguments[0] as DeliveryTask
            null
        }

    private val workspaceManager: SessionWorkspaceManager =
        Mockito.mock(SessionWorkspaceManager::class.java) { call -> if (call.method.name == "enabled") true else null }

    private val settings: DeliverySettingsResolver = Mockito.mock(DeliverySettingsResolver::class.java)
    private val jiraClient: JiraClient = Mockito.mock(JiraClient::class.java)
    private val taskRepository: DeliveryTaskRepository = Mockito.mock(DeliveryTaskRepository::class.java)

    private val lifecycle =
        DeliveryLifecycleService(
            insightRepository = Mockito.mock(DeliveryInsightRepository::class.java),
            jiraClient = jiraClient,
            credentialResolver = Mockito.mock(CredentialResolver::class.java),
            deliverySettingsResolver = settings,
            workspaceManager = workspaceManager,
            taskJiraStatusService = TaskJiraStatusService(jiraClient, settings),
            taskGitHubTroubleService = troubleRecorder(taskRepository),
            gitExecutor = GitExecutor(),
            phaseDocuments = Mockito.mock(PhaseDocumentWorkspace::class.java),
            documentStore = Mockito.mock(PhaseDocumentStore::class.java),
            storageTargets = Mockito.mock(DocumentStorageTargets::class.java),
            sourceCollectorService = sourceCollectorService,
        )

    /** A task in DESIGN, past its first phase: the start makes no Jira move of its own here. */
    private fun task(repoIndex: Int): Pair<DeliveryTask, DeliveryRepoTarget> {
        val task = DeliveryTask(issueKey = "ACME-1", phase = DeliveryPhase.DESIGN)
        task.currentRepoIndex = repoIndex
        return task to DeliveryRepoTarget(taskId = UUID.randomUUID(), repo = "core", branch = "feature/ACME-1")
    }

    @Test
    fun `the first repository's start tells the collector`() {
        val (task, target) = task(repoIndex = 0)

        lifecycle.onPhaseStart(task, target)

        assertThat(told).containsExactly(task)
    }

    @Test
    fun `the next repositories of the same phase do not tell it again`() {
        val (task, target) = task(repoIndex = 1)

        lifecycle.onPhaseStart(task, target)

        assertThat(told).isEmpty()
    }
}
