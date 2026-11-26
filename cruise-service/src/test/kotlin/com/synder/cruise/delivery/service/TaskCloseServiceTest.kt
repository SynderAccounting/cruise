package com.synder.cruise.delivery.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.docs.DocumentStorageTargets
import com.synder.cruise.delivery.docs.PhaseDocumentStore
import com.synder.cruise.delivery.docs.PhaseDocumentWorkspace
import com.synder.cruise.delivery.domain.BugFixStatus
import com.synder.cruise.delivery.domain.DeliveryBugFix
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.dto.CloseTaskRequest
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
import com.synder.cruise.integration.github.GitHubPr
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.sources.canonicalSourceSettings
import java.io.File
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentMatchers
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.lenient
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.http.HttpStatus
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder

@Suppress("UNCHECKED_CAST")
private fun <T> anyOfType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

private fun anyUuid(): UUID = ArgumentMatchers.any(UUID::class.java) ?: UUID(0, 0)

/**
 * Close as done: who may by the project's matrix, the reason it needs, and what it does — whatever runs is stopped as Stop
 * stops it, the task goes to Done as a close does, and its pull requests, Jira issue and bug fixes are dealt with as asked.
 */
class TaskCloseServiceTest {
    private val repository = mock(DeliveryTaskRepository::class.java)
    private val settings = mock(DeliverySettingsResolver::class.java)
    private val gitHub = mock(GitHubClient::class.java)
    private val sessions = mock(AgentSessionManager::class.java)
    private val workspaces = mock(SessionWorkspaceManager::class.java)
    private val lifecycle = mock(DeliveryLifecycleService::class.java)
    private val external = mock(ExternalAgentDispatchService::class.java)
    private val handovers = mock(JiraHandoverService::class.java)
    private val bugFixes = mock(DeliveryBugFixRepository::class.java)
    private val jira = mock(JiraClient::class.java)
    private val taskLog = taskLogSpy(repository)

    @TempDir lateinit var reposDir: File

    private lateinit var deliveryService: DeliveryService
    private lateinit var taskCloseService: TaskCloseService

    /** What [DeliveryTaskRepository.findById] answers: the task as it is now. */
    private var current: DeliveryTask? = null

    @BeforeEach
    fun setUp() {
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(reposDir.absolutePath)
        `when`(settings.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("backend")
        `when`(settings.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("acme-org")
        `when`(repository.findById(anyUuid())).thenAnswer { Optional.ofNullable(current) }
        lenient()
            .`when`(gitHub.getPr(anyString(), anyString(), anyInt()))
            .thenAnswer { GitHubPr(it.getArgument(2), "t", "open", "head", "main", "dev", emptyList()) }
        val teardown = RepoTargetTeardownService(gitHub, workspaces, GitExecutor(), settings)
        deliveryService =
            DeliveryService(
                repository,
                jira,
                sessions,
                gitHub,
                lifecycle,
                settings,
                mock(DeliveryPhasesResolver::class.java),
                workspaces,
                mock(PhaseDocumentWorkspace::class.java),
                mock(DeliveryRepoTargetRepository::class.java),
                teardown,
                noPersonalTokens(),
                troubleRecorder(taskLog = taskLog),
                mock(QaDeployService::class.java),
                JiraPhaseContextReader(jira, JiraImageStore(jira, settings), noFigma(), settings, canonicalSourceSettings()),
                mock(ReviewHandoffService::class.java),
                bugFixes,
                mock(DeliveryBugFixPrRepository::class.java),
                mock(PhaseExecutor::class.java),
                external,
                PhaseExecutorPolicyService(mock(DeliverySettingsResolver::class.java), mock(DeliveryAgentRepository::class.java)),
                mock(PhaseExecutionRepository::class.java),
                mock(PhaseDocumentStore::class.java),
                mock(DocumentStorageTargets::class.java),
                PhaseTimeline(taskWriter(repository), taskLog),
                taskLog,
                taskWriter(repository),
                startsInPlace(sessions),
                handovers,
            )
        taskCloseService =
            TaskCloseService(
                repository,
                deliveryService,
                lifecycle,
                settings,
                gitHub,
                teardown,
                noPersonalTokens(),
                bugFixes,
                taskWriter(repository),
                taskLog,
            )
    }

    @AfterEach
    fun tearDown() {
        SecurityContextHolder.clearContext()
        AuditNote.take()
    }

    private fun signIn(
        email: String,
        vararg roles: String,
    ) {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken(email, "x", roles.map { SimpleGrantedAuthority("ROLE_$it") })
    }

    /** The project's who-may-close matrix. */
    private fun matrix(vararg rows: Pair<String, List<String>>) {
        `when`(settings.getStringListMap(DeliverySettingKeys.CLOSE_BY_ROLE, emptyMap())).thenReturn(rows.toMap())
    }

    /** ACME-90 in [phase] and [status], with a backend pull request in [prState]. */
    private fun task(
        phase: DeliveryPhase = DeliveryPhase.IMPLEMENT,
        status: PhaseStatus = PhaseStatus.WAITING_APPROVAL,
        prState: String? = PrState.OPEN.name,
    ): DeliveryTask {
        val id = UUID.randomUUID()
        val t =
            DeliveryTask(
                issueKey = "ACME-90",
                summary = "Remove the old export",
                phases = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT",
                phase = phase,
                phaseStatus = status,
            )
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(t, id)
        t.repoTargets.add(
            DeliveryRepoTarget(
                taskId = id,
                repo = "backend",
                branch = "ACME-90-AI-export",
                branchCreated = true,
                prUrl = "https://github.com/acme-org/backend/pull/3",
                prState = prState,
                reviewMonitorActive = true,
            ),
        )
        current = t
        return t
    }

    private fun close(
        t: DeliveryTask,
        moveJira: Boolean = false,
        closePullRequests: Boolean = false,
        reason: String? = "Done by hand in the backend repository",
    ) = taskCloseService.close(t.id!!, CloseTaskRequest(moveJira = moveJira, closePullRequests = closePullRequests, reason = reason))

    @Test
    fun `a role the matrix names closes the task at its phase, and the task is Done as a close leaves it`() {
        matrix(Roles.DEVELOPER to listOf("RESEARCH", "IMPLEMENT"))
        signIn("dev@acme.example", Roles.DEVELOPER)
        val t = task()

        val outcome = close(t)

        assertThat(t.phase).isEqualTo(DeliveryPhase.DONE)
        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.COMPLETED)
        assertThat(t.completedAt).isNotNull()
        assertThat(t.phasesList()).describedAs("the phases are kept").contains(DeliveryPhase.REVIEW, DeliveryPhase.TESTING)
        assertThat(t.repoTargets.single().reviewMonitorActive).isFalse()
        assertThat(outcome.done).contains("Moved ACME-90 to Done from Implement")
        assertThat(taskLog.textAppendedTo(t)).contains("Closed as done at Implement by dev@acme.example: Done by hand in the backend repository")
        assertThat(AuditNote.take()).contains("ACME-90: closed as done at IMPLEMENT")
        verify(lifecycle).onClosedAsDone(t, "Closed as done at Implement by dev@acme.example: Done by hand in the backend repository", false)
    }

    @Test
    fun `the task page is told who may close it`() {
        matrix(Roles.DEVELOPER to listOf("IMPLEMENT"))
        val t = task()

        signIn("dev@acme.example", Roles.DEVELOPER)
        assertThat(deliveryService.getById(t.id!!).canClose).isTrue()
        signIn("qa@acme.example", Roles.QA)
        assertThat(deliveryService.getById(t.id!!).canClose).isFalse()
    }

    @Test
    fun `a role the matrix does not name at the task's phase is refused with who may`() {
        matrix(Roles.DEVELOPER to listOf("IMPLEMENT"), Roles.LEAD to listOf("REVIEW"))
        signIn("dev@acme.example", Roles.DEVELOPER, Roles.QA)
        val t = task(DeliveryPhase.REVIEW)

        val e = assertThrows<TaskActionRefusal> { close(t) }

        assertThat(e.status).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(e.code).isEqualTo(TaskActionRefusal.CLOSE_NOT_ALLOWED)
        assertThat(e.message).contains("You may not close ACME-90 at Review").contains("Lead").contains("Project settings → Tasks")
        assertThat(t.phase).isEqualTo(DeliveryPhase.REVIEW)
    }

    @Test
    fun `the organization's manager always may, whatever the matrix says`() {
        matrix()
        signIn("boss@acme.example", Roles.MANAGER)
        val t = task(DeliveryPhase.TESTING)

        close(t)

        assertThat(t.phase).isEqualTo(DeliveryPhase.DONE)
    }

    @Test
    fun `a blank reason is refused before anything happens`() {
        signIn("boss@acme.example", Roles.MANAGER)
        val t = task()

        val e = assertThrows<TaskActionRefusal> { close(t, reason = "  ") }

        assertThat(e.status).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(e.code).isEqualTo(TaskActionRefusal.REASON_REQUIRED)
        assertThat(t.phase).isEqualTo(DeliveryPhase.IMPLEMENT)
    }

    @Test
    fun `a done task is not closed again`() {
        signIn("boss@acme.example", Roles.MANAGER)
        val t = task(DeliveryPhase.DONE, PhaseStatus.COMPLETED)

        assertThat(assertThrows<TaskActionRefusal> { close(t) }.code).isEqualTo(TaskActionRefusal.ALREADY_DONE)
    }

    @Test
    fun `a running session is stopped as Stop stops it, and nothing external lands afterwards`() {
        signIn("boss@acme.example", Roles.MANAGER)
        val t = task(status = PhaseStatus.RUNNING)
        `when`(sessions.abortSession(t.id!!)).thenReturn(true)

        val outcome = close(t)

        verify(sessions).abortSession(t.id!!)
        verify(external).abandonActive(eq(t.id!!) ?: t.id!!, anyString())
        assertThat(outcome.done.first()).isEqualTo("Stopped the running session")
        assertThat(t.phase).isEqualTo(DeliveryPhase.DONE)
        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.COMPLETED)
    }

    @Test
    fun `asked to, the open pull request is closed and its branch deleted, a merged one stays as it is`() {
        signIn("boss@acme.example", Roles.MANAGER)
        val t = task()
        t.repoTargets.add(
            DeliveryRepoTarget(
                taskId = t.id!!,
                repo = "web",
                branch = "ACME-90-AI-export",
                branchCreated = true,
                prUrl = "https://github.com/acme-org/web/pull/8",
                prState = PrState.MERGED.name,
            ),
        )

        val outcome = close(t, closePullRequests = true)

        verify(gitHub).closePr("acme-org", "backend", 3)
        verify(gitHub).deleteBranch("acme-org", "backend", "ACME-90-AI-export")
        verify(gitHub, never()).closePr("acme-org", "web", 8)
        assertThat(t.repoTargets.first { it.repo == "backend" }.prState).isEqualTo(PrState.CLOSED.name)
        assertThat(t.repoTargets.first { it.repo == "web" }.prState).isEqualTo(PrState.MERGED.name)
        assertThat(outcome.done).contains("Closed backend #3 and deleted its branch ACME-90-AI-export")
    }

    @Test
    fun `not asked to, the pull requests are left open`() {
        signIn("boss@acme.example", Roles.MANAGER)
        val t = task()

        close(t)

        verify(gitHub, never()).closePr(anyString(), anyString(), anyInt())
        assertThat(t.repoTargets.single().prState).isEqualTo(PrState.OPEN.name)
    }

    @Test
    fun `asked to, the Jira issue is moved through the project's status map`() {
        signIn("boss@acme.example", Roles.MANAGER)
        val t = task()
        `when`(lifecycle.onClosedAsDone(anyOfType(DeliveryTask::class.java), anyString(), eq(true))).thenAnswer {
            (it.arguments[0] as DeliveryTask).jiraStatus = "MERGE TO PROD"
            null
        }

        val outcome = close(t, moveJira = true)

        assertThat(outcome.done).contains("Moved the Jira issue to MERGE TO PROD")
        assertThat(t.jiraStatus).isEqualTo("MERGE TO PROD")
    }

    @Test
    fun `a project with no Done status gets the task closed anyway, and is told Jira was not moved`() {
        signIn("boss@acme.example", Roles.MANAGER)
        val t = task()
        `when`(lifecycle.onClosedAsDone(anyOfType(DeliveryTask::class.java), anyString(), eq(true)))
            .thenReturn("the project names no Done status in its Jira status map (Project settings → Jira)")

        val outcome = close(t, moveJira = true)

        assertThat(t.phase).isEqualTo(DeliveryPhase.DONE)
        assertThat(outcome.warnings).contains("Jira was not moved: the project names no Done status in its Jira status map (Project settings → Jira)")
        assertThat(taskLog.textAppendedTo(t)).contains("Jira was not moved: the project names no Done status")
    }

    @Test
    fun `a bug fix still pending is left, and the answer says so`() {
        signIn("boss@acme.example", Roles.MANAGER)
        val t = task(DeliveryPhase.TESTING)
        `when`(bugFixes.findByTaskId(t.id!!)).thenReturn(listOf(DeliveryBugFix(taskId = t.id!!, bugKey = "ACME-91", status = BugFixStatus.PENDING)))

        val outcome = close(t)

        assertThat(outcome.warnings.single()).contains("ACME-91 (pending)").contains("no Stop of its own")
    }
}
