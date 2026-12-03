package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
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
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.sources.collector.service.SourceCollectorService
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

/**
 * The session-start line is both a thing humans read and the boundary the per-target insight extraction
 * slices the log on. Those two duties are why the marker itself has one owner: appending a timestamp must
 * not stop [DeliveryLifecycleService] from finding the boundary.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SessionStartMarkerTest {
    @Mock lateinit var taskRepository: DeliveryTaskRepository

    @Mock lateinit var insightRepository: DeliveryInsightRepository

    @Mock lateinit var jiraClient: JiraClient

    @Mock lateinit var credentialResolver: CredentialResolver

    @Mock lateinit var deliverySettingsResolver: DeliverySettingsResolver

    @Mock lateinit var workspaceManager: SessionWorkspaceManager

    private lateinit var deliveryLifecycleService: DeliveryLifecycleService

    @BeforeEach
    fun setUp() {
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn("/tmp/repos")
        deliveryLifecycleService =
            DeliveryLifecycleService(
                insightRepository = insightRepository,
                jiraClient = jiraClient,
                credentialResolver = credentialResolver,
                deliverySettingsResolver = deliverySettingsResolver,
                workspaceManager = workspaceManager,
                taskJiraStatusService = TaskJiraStatusService(jiraClient, deliverySettingsResolver),
                taskGitHubTroubleService = troubleRecorder(taskRepository),
                gitExecutor = GitExecutor(),
                phaseDocuments = Mockito.mock(PhaseDocumentWorkspace::class.java),
                documentStore = Mockito.mock(PhaseDocumentStore::class.java),
                storageTargets = Mockito.mock(DocumentStorageTargets::class.java),
                sourceCollectorService = Mockito.mock(SourceCollectorService::class.java),
                taskLog = TaskLog(taskRepository),
            )
    }

    @Test
    fun `the marker names the repo and the phase`() {
        assertThat(DeliveryLifecycleService.sessionStartMarker("backend", DeliveryPhase.RESEARCH))
            .isEqualTo("=== SESSION START: backend (RESEARCH) ===")
    }

    @Test
    fun `the session-start line carries a UTC timestamp after the marker`() {
        val line = DeliveryService.sessionStartLine("backend", DeliveryPhase.RESEARCH, Instant.parse("2026-08-05T14:52:03Z"))

        assertThat(line).startsWith(DeliveryLifecycleService.sessionStartMarker("backend", DeliveryPhase.RESEARCH))
        assertThat(line).isEqualTo("=== SESSION START: backend (RESEARCH) === 2026-08-05 14:52:03 UTC")
    }

    /** The regression guard: a timestamped line must still be found as a boundary. */
    @Test
    fun `insight extraction still slices the log at a timestamped session start`() {
        val task = DeliveryTask(issueKey = "ACME-1", phase = DeliveryPhase.RESEARCH)
        val id = UUID.randomUUID()
        val f = BaseEntity::class.java.getDeclaredField("id")
        f.isAccessible = true
        f.set(task, id)
        val target = DeliveryRepoTarget(taskId = id, repo = "backend", branch = "ACME-1-AI")
        `when`(taskRepository.logOf(id)).thenReturn(
            "work from an EARLIER target\n" +
                DeliveryService.sessionStartLine("backend", DeliveryPhase.RESEARCH, Instant.parse("2026-08-05T14:52:03Z")) +
                "\nwork from THIS target\n",
        )

        val scoped = deliveryLifecycleService.scopedSessionLog(task, target)

        assertThat(scoped).contains("work from THIS target")
        assertThat(scoped).doesNotContain("work from an EARLIER target")
    }
}
