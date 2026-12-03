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
import com.synder.cruise.delivery.repository.DeliveryInsightRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.sources.collector.service.SourceCollectorService
import java.io.File
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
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

private fun anyText(): String = ArgumentMatchers.anyString() ?: ""

/**
 * A phase whose GitHub work the token refused has to say so and stop.
 *
 * The agent opens the pull request itself, inside its own process, under the owner's token — so a token
 * without access raises nothing the portal can catch: `gh` prints the refusal, the session exits 0, and the
 * phase looks finished with nothing on GitHub. Reading the session's own log back is where that failure
 * exists, and the bar has to be high enough that a healthy run is never failed for the words it happens to
 * print.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class GitHubTokenTroubleTest {
    @Mock lateinit var taskRepository: DeliveryTaskRepository

    @Mock lateinit var insightRepository: DeliveryInsightRepository

    @Mock lateinit var jiraClient: JiraClient

    @Mock lateinit var credentialResolver: CredentialResolver

    @Mock lateinit var settings: DeliverySettingsResolver

    @Mock lateinit var workspaceManager: SessionWorkspaceManager

    @Mock lateinit var earlyReviewersService: EarlyReviewersService

    private lateinit var deliveryLifecycleService: DeliveryLifecycleService

    private val taskLog by lazy { taskLogSpy(taskRepository) }

    @BeforeEach
    fun setUp() {
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn("/tmp/repos")
        // No docs directory on disk for any task here, so the docs commit/push is skipped and what these
        // tests exercise is the log diagnosis alone.
        `when`(workspaceManager.sessionDir(anyText(), anyText())).thenReturn(File("/tmp/does-not-exist-${UUID.randomUUID()}"))
        deliveryLifecycleService =
            DeliveryLifecycleService(
                insightRepository = insightRepository,
                jiraClient = jiraClient,
                credentialResolver = credentialResolver,
                deliverySettingsResolver = settings,
                workspaceManager = workspaceManager,
                taskJiraStatusService = TaskJiraStatusService(jiraClient, settings),
                taskGitHubTroubleService = troubleRecorder(taskRepository, taskLog),
                gitExecutor = GitExecutor(),
                phaseDocuments = Mockito.mock(PhaseDocumentWorkspace::class.java),
                documentStore = Mockito.mock(PhaseDocumentStore::class.java),
                storageTargets = Mockito.mock(DocumentStorageTargets::class.java),
                sourceCollectorService = Mockito.mock(SourceCollectorService::class.java),
                earlyReviewersService = earlyReviewersService,
                taskLog = taskLog,
            )
    }

    private fun taskWith(
        phase: DeliveryPhase,
        log: String,
        prUrl: String? = null,
    ): Pair<DeliveryTask, DeliveryRepoTarget> {
        val task =
            DeliveryTask(
                issueKey = "ACME-9",
                phase = phase,
                phaseStatus = PhaseStatus.WAITING_APPROVAL,
                startedBy = "tim@acme.example",
            )
        val id = UUID.randomUUID()
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(task, id)
        val target = DeliveryRepoTarget(taskId = id, repo = "backend", branch = "ACME-9-x", prUrl = prUrl)
        task.repoTargets.add(target)
        `when`(taskRepository.logOf(id)).thenReturn(DeliveryLifecycleService.sessionStartMarker("backend", phase) + "\n" + log)
        return task to target
    }

    @Test
    fun `an IMPLEMENT phase that could not open its pull request fails and says whose token`() {
        val (task, target) =
            taskWith(
                DeliveryPhase.IMPLEMENT,
                """
                Pushing branch...
                gh: Not Found (HTTP 404)
                """.trimIndent(),
            )

        CredentialResolver.withCredentials(mapOf(TaskGitHubIdentityService.GITHUB_TOKEN_OWNER to "tim@acme.example")) {
            deliveryLifecycleService.onTargetComplete(task, target)
        }

        assertNotNull(task.githubTokenError)
        assertTrue(task.githubTokenError!!.contains("tim@acme.example"), task.githubTokenError!!)
        assertTrue(task.githubTokenError!!.contains("backend"), task.githubTokenError!!)
        assertEquals(PhaseStatus.FAILED, task.phaseStatus, "a phase with no pull request must not read as finished")
        assertNotNull(task.githubTokenErrorAt)
        assertTrue(taskLog.textAppendedTo(task).contains("GITHUB TOKEN PROBLEM"), "the task log carries it too")
    }

    @Test
    fun `an unambiguous refusal fails any phase, pull request or not`() {
        val (task, target) =
            taskWith(
                DeliveryPhase.RESEARCH,
                "remote: Permission to acme-org/backend.git denied to devops-dev.",
            )

        deliveryLifecycleService.onTargetComplete(task, target)

        assertNotNull(task.githubTokenError)
        assertEquals(PhaseStatus.FAILED, task.phaseStatus)
    }

    @Test
    fun `the portal's own token is named when the work did not run as anybody`() {
        val (task, target) = taskWith(DeliveryPhase.IMPLEMENT, "gh: Not Found (HTTP 404)")

        deliveryLifecycleService.onTargetComplete(task, target)

        assertTrue(task.githubTokenError!!.contains("portal"), task.githubTokenError!!)
    }

    @Test
    fun `a 404 in the log of a phase that DID open its pull request is not a token problem`() {
        val (task, target) =
            taskWith(
                DeliveryPhase.IMPLEMENT,
                "gh: Not Found (HTTP 404)\nOpened https://github.com/acme-org/backend/pull/7519",
                prUrl = "https://github.com/acme-org/backend/pull/7519",
            )

        deliveryLifecycleService.onTargetComplete(task, target)

        assertNull(task.githubTokenError, "the work landed; a 404 while reading something else is not a failure")
        assertEquals(PhaseStatus.WAITING_APPROVAL, task.phaseStatus)
    }

    @Test
    fun `a healthy session is left alone`() {
        val (task, target) =
            taskWith(
                DeliveryPhase.IMPLEMENT,
                """
                403 assertions passed
                Access denied by our own AccessGuard in the test fixture
                Opened https://github.com/acme-org/backend/pull/7519
                """.trimIndent(),
                prUrl = "https://github.com/acme-org/backend/pull/7519",
            )

        deliveryLifecycleService.onTargetComplete(task, target)

        assertNull(task.githubTokenError)
        assertEquals(PhaseStatus.WAITING_APPROVAL, task.phaseStatus)
    }

    @Test
    fun `a healthy Implement session asks its pull request's early reviewers`() {
        val (task, target) =
            taskWith(
                DeliveryPhase.IMPLEMENT,
                "Opened https://github.com/acme-org/backend/pull/7519",
                prUrl = "https://github.com/acme-org/backend/pull/7519",
            )

        deliveryLifecycleService.onTargetComplete(task, target)

        verify(earlyReviewersService).requestFor(task, target)
    }

    @Test
    fun `a session whose token was found broken asks no early reviewers — they would fail on the same token`() {
        val (task, target) = taskWith(DeliveryPhase.IMPLEMENT, "remote: Permission to acme-org/backend.git denied to tim.")

        deliveryLifecycleService.onTargetComplete(task, target)

        assertNotNull(task.githubTokenError)
        verify(earlyReviewersService, never()).requestFor(task, target)
    }

    @Test
    fun `only Implement asks early reviewers at its end`() {
        val (task, target) = taskWith(DeliveryPhase.REVIEW, "All comments answered.", prUrl = "https://github.com/acme-org/backend/pull/7519")

        deliveryLifecycleService.onTargetComplete(task, target)

        verify(earlyReviewersService, never()).requestFor(task, target)
    }
}
