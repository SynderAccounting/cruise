package com.synder.cruise.delivery.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.delivery.docs.DocumentStorageTargets
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.execution.ExecutionSpec
import com.synder.cruise.delivery.execution.PhaseExecutor
import com.synder.cruise.delivery.prompts.PromptSource
import com.synder.cruise.delivery.prompts.PromptTemplates
import com.synder.cruise.delivery.prompts.TemplateUse
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.github.GitHubReview
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.jira.JiraComment
import com.synder.cruise.integration.jira.JiraIssue
import com.synder.cruise.notifications.jiraNotifier
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.sources.canonicalSourceSettings
import com.synder.cruise.sources.collector.domain.SnapshotStatus
import com.synder.cruise.sources.collector.service.PhaseSnapshot
import com.synder.cruise.sources.collector.service.SnapshotReadingService
import java.io.File
import java.nio.file.Path
import java.time.Instant
import java.util.Optional
import java.util.UUID
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers
import org.mockito.ArgumentMatchers.anyList
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.lenient
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension

@Suppress("UNCHECKED_CAST")
private fun <T> anyOfType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

private fun anyString(): String = ArgumentMatchers.any(String::class.java) ?: ""

private fun anyUuid(): UUID = ArgumentMatchers.any(UUID::class.java) ?: UUID(0, 0)

private fun anyComplete(): ((UUID, Boolean) -> Unit)? = ArgumentMatchers.any()

private fun anySpec(): ExecutionSpec =
    ArgumentMatchers.any(ExecutionSpec::class.java)
        ?: ExecutionSpec(ExecutionKind.QA_REWORK, UUID(0, 0), "", "", "", null)

/** Kotlin-safe argThat over the execution spec — the matcher probes with null, hence the guard. */
private fun specThat(predicate: (ExecutionSpec) -> Boolean): ExecutionSpec =
    ArgumentMatchers.argThat<ExecutionSpec> { it != null && predicate(it) }
        ?: ExecutionSpec(ExecutionKind.QA_REWORK, UUID(0, 0), "", "", "", null)

private fun anyStringList(): List<String> = ArgumentMatchers.anyList()

private fun containsText(substring: String): String = ArgumentMatchers.contains(substring) ?: ""

// ArgumentMatchers.eq() returns null (a placeholder); Kotlin rejects null for non-null params, so
// coalesce back to the value — the matcher itself is already registered by the eq() call.
private fun <T> eqTo(value: T): T = ArgumentMatchers.eq(value) ?: value

@ExtendWith(MockitoExtension::class)
class QaCommentReworkServiceTest {
    @Mock lateinit var taskRepository: DeliveryTaskRepository

    @Mock lateinit var jiraClient: JiraClient

    @Mock lateinit var gitHubClient: GitHubClient

    @Mock lateinit var agentSessionManager: AgentSessionManager

    @Mock lateinit var phaseExecutor: PhaseExecutor

    @Mock lateinit var deliverySettingsResolver: DeliverySettingsResolver

    @Mock lateinit var workspaceManager: SessionWorkspaceManager

    @Mock lateinit var gitExecutor: GitExecutor

    private lateinit var qaCommentReworkService: QaCommentReworkService

    private val t0: Instant = Instant.parse("2026-07-20T10:00:00Z")
    private val t1: Instant = Instant.parse("2026-07-20T11:00:00Z")

    @BeforeEach
    fun setUp() {
        qaCommentReworkService =
            QaCommentReworkService(
                taskRepository,
                jiraClient,
                gitHubClient,
                agentSessionManager,
                deliverySettingsResolver,
                workspaceManager,
                gitExecutor,
                TaskJiraStatusService(jiraClient, deliverySettingsResolver),
                noPersonalTokens(),
                troubleRecorder(taskRepository),
                phaseExecutor,
                taskWriter(taskRepository),
                canonicalSourceSettings(),
                DocumentStorageTargets(deliverySettingsResolver),
                notifierService = jiraNotifier(jiraClient, deliverySettingsResolver, taskLogSpy(taskRepository)),
            )
        // Config defaults used across paths — lenient so unused ones don't fail strict stubbing.
        lenient().`when`(deliverySettingsResolver.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("acme-org")
        lenient().`when`(deliverySettingsResolver.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("backend")
        lenient().`when`(deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn("/opt/repos")
        lenient().`when`(deliverySettingsResolver.getString(DeliverySettingKeys.BASE_BRANCH, "")).thenReturn("production")
        lenient().`when`(deliverySettingsResolver.getString(DeliverySettingKeys.BOT_GITHUB_LOGIN, "")).thenReturn("ai-bot")
        lenient().`when`(deliverySettingsResolver.getString(DeliverySettingKeys.REVIEWERS_FRONTEND, "")).thenReturn("")
        TestWorkflow.named(deliverySettingsResolver)
        lenient().`when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)).thenReturn(true)
    }

    /**
     * [QaCommentReworkService.manualRework] records an [AuditNote] for the audit summary; in production
     * [com.synder.cruise.audit.AuditAspect] takes (and thereby clears) it on the way out. There is no
     * aspect here, so the note would stay on the shared JUnit thread and leak into whatever test class runs
     * next — AuditNoteTest asserts an untouched thread is clean.
     */
    @AfterEach
    fun drainAuditNote() {
        AuditNote.take()
    }

    /** Each target's worktree, named as SessionWorkspaceManager.prepare names it. */
    private fun preparesWorktrees() {
        `when`(workspaceManager.prepare(anyString(), anyString(), anyOfType(WorkspaceSpec::class.java))).thenAnswer {
            ".worktrees/${it.getArgument<String>(1)}/${it.getArgument<String>(0)}"
        }
    }

    private fun qaTask(watermark: Instant?): DeliveryTask {
        val task =
            DeliveryTask(
                issueKey = "ACME-1",
                summary = "Something",
                phases = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT",
                phase = DeliveryPhase.TESTING,
                phaseStatus = PhaseStatus.WAITING_APPROVAL,
            )
        setId(task, UUID.randomUUID())
        task.createdAt = t0
        task.qaCommentWatermark = watermark
        task.repoTargets.add(
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-1-AI",
                prUrl = "https://github.com/acme-org/backend/pull/42",
            ),
        )
        return task
    }

    /** QA task with two PR-bearing repos, in targetsSorted order: the primary one, then listener. */
    private fun qaTaskWithTwoRepos(): DeliveryTask {
        val task = qaTask(watermark = t0)
        task.repoTargets.add(
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "listener",
                branch = "ACME-1-AI",
                prUrl = "https://github.com/acme-org/listener/pull/9",
            ),
        )
        return task
    }

    private fun jiraIssue(
        key: String,
        status: String,
    ) = JiraIssue(
        key = key,
        summary = "Issue $key",
        status = status,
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
        testServer = null,
        description = "desc",
    )

    private fun setId(
        entity: Any,
        id: UUID,
    ) {
        val field = BaseEntity::class.java.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    @Test
    fun `onReworkComplete with a changed target transitions and re-requests review`() {
        val task = qaTask(watermark = t0)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(gitExecutor.run(anyOfType(File::class.java), anyStringList())).thenReturn(GitResult(true, 0, "sha-after"))
        `when`(gitHubClient.getPrReviews("acme-org", "backend", 42)).thenReturn(listOf(GitHubReview(state = "APPROVED", user = "alice")))

        val prepared = listOf(QaCommentReworkService.PreparedTarget("backend", "ACME-1-AI", "backend", 42, "sha-before"))
        qaCommentReworkService.onReworkComplete(task.id!!, prepared, t1)

        verify(gitHubClient).requestReviewers("acme-org", "backend", 42, listOf("alice"))
        verify(jiraClient).transitionToStatus("ACME-1", "QUEUED FOR TEST")
        verify(jiraClient).addMultilineCommentWithMentions(eqTo("ACME-1"), containsText("reworked per QA comment"), anyList())
        assertEquals(t1, task.qaCommentWatermark)
        assertEquals(PhaseStatus.WAITING_APPROVAL, task.phaseStatus)
    }

    @Test
    fun `a rework that changed the branch forgets the QA agent verdict`() {
        // The agent tested code that is no longer on the branch, and while its verdict stands the QA queue
        // skips the task — so the rework it was told about would never be retested.
        val task = qaTask(watermark = t0)
        task.qaAgentResolution = "PASSED"
        task.qaAgentResolutionAt = t0
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(gitExecutor.run(anyOfType(File::class.java), anyStringList())).thenReturn(GitResult(true, 0, "sha-after"))

        qaCommentReworkService.onReworkComplete(
            task.id!!,
            listOf(QaCommentReworkService.PreparedTarget("backend", "ACME-1-AI", "backend", 42, "sha-before")),
            t1,
        )

        assertNull(task.qaAgentResolution)
        assertNull(task.qaAgentResolutionAt)
    }

    @Test
    fun `a rework that changed nothing keeps the verdict — the build is the one that was tested`() {
        val task = qaTask(watermark = t0)
        task.qaAgentResolution = "PASSED"
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(gitExecutor.run(anyOfType(File::class.java), anyStringList())).thenReturn(GitResult(true, 0, "sha-before"))

        qaCommentReworkService.onReworkComplete(
            task.id!!,
            listOf(QaCommentReworkService.PreparedTarget("backend", "ACME-1-AI", "backend", 42, "sha-before")),
            t1,
        )

        assertEquals("PASSED", task.qaAgentResolution)
    }

    @Test
    fun `onReworkComplete with no change comments nothing-actionable and stays in rework`() {
        val task = qaTask(watermark = t0)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(gitExecutor.run(anyOfType(File::class.java), anyStringList())).thenReturn(GitResult(true, 0, "sha-before"))

        val prepared = listOf(QaCommentReworkService.PreparedTarget("backend", "ACME-1-AI", "backend", 42, "sha-before"))
        qaCommentReworkService.onReworkComplete(task.id!!, prepared, t1)

        verify(jiraClient).addMultilineCommentWithMentions(eqTo("ACME-1"), containsText("no actionable"), anyList())
        verify(jiraClient, never()).transitionToStatus(anyString(), anyString())
        verify(gitHubClient, never()).requestReviewers(anyString(), anyString(), ArgumentMatchers.anyInt(), anyStringList())
        assertEquals(t1, task.qaCommentWatermark)
        assertEquals(PhaseStatus.WAITING_APPROVAL, task.phaseStatus)
    }

    @Test
    fun `manualRework with a typed comment aborts the running session and starts fresh`() {
        val task = qaTask(watermark = t0)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(agentSessionManager.isSessionActive(task.id!!)).thenReturn(true)
        preparesWorktrees()
        `when`(gitExecutor.run(anyOfType(File::class.java), anyStringList())).thenReturn(GitResult(true, 0, "sha"))
        `when`(phaseExecutor.startForTask(anySpec(), anyComplete())).thenReturn(true)

        val started = qaCommentReworkService.manualRework(task.id!!, "please fix the total")

        assertTrue(started)
        verify(agentSessionManager).abortSession(task.id!!)
        verify(
            phaseExecutor,
        ).startForTask(
            specThat {
                it.prompt.contains("please fix the total") && it.phaseKey == "TESTING" && it.returnStatus == PhaseStatus.WAITING_APPROVAL
            },
            anyComplete(),
        )
        assertEquals(PhaseStatus.RUNNING, task.phaseStatus)
    }

    @Test
    fun `manualRework with a blank comment falls back to latest human Jira comments`() {
        val task = qaTask(watermark = t0)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(jiraClient.getComments("ACME-1", 50)).thenReturn(listOf(JiraComment(author = "qa", created = t1, text = "still broken")))
        preparesWorktrees()
        `when`(gitExecutor.run(anyOfType(File::class.java), anyStringList())).thenReturn(GitResult(true, 0, "sha"))
        `when`(phaseExecutor.startForTask(anySpec(), anyComplete())).thenReturn(true)

        val started = qaCommentReworkService.manualRework(task.id!!, "   ")

        assertTrue(started)
        verify(phaseExecutor).startForTask(
            specThat {
                it.prompt.contains("still broken") &&
                    it.phaseKey == "TESTING" &&
                    it.promptTemplates == mapOf("PROJECT_RULES" to TemplateUse(PromptSource.BUILTIN, null))
            },
            anyComplete(),
        )
    }

    @Test
    fun `manualRework with blank comment and no Jira comments throws`() {
        val task = qaTask(watermark = t0)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(jiraClient.getComments("ACME-1", 50)).thenReturn(emptyList())

        assertThrows(IllegalStateException::class.java) { qaCommentReworkService.manualRework(task.id!!, null) }
        verify(phaseExecutor, never()).startForTask(anySpec(), anyComplete())
    }

    @Test
    fun `manualRework outside the QA phase throws`() {
        val task =
            DeliveryTask(issueKey = "ACME-1", phase = DeliveryPhase.REVIEW, phaseStatus = PhaseStatus.WAITING_APPROVAL)
        setId(task, UUID.randomUUID())
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))

        assertThrows(IllegalStateException::class.java) { qaCommentReworkService.manualRework(task.id!!, "fix it") }
    }

    /** A rework the launch gate refuses — the project's Claude subscription paused — is a 409 that costs nothing. */
    @Test
    fun `manualRework the launch gate refuses is a 409, and the running session is not aborted`() {
        val task = qaTask(watermark = t0)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        doThrow(
            LocalSessionRefused("Claude's usage limit was reached — Backend's queue is paused until a manager resumes it or replaces the token"),
        ).`when`(agentSessionManager).checkLaunch(task.id!!, "TESTING", false)

        val refused = assertThrows(LocalSessionRefused::class.java) { qaCommentReworkService.manualRework(task.id!!, "fix it") }

        assertEquals(
            "Claude's usage limit was reached — Backend's queue is paused until a manager resumes it or replaces the token",
            refused.message,
        )
        verify(agentSessionManager, never()).abortSession(task.id!!)
        verify(phaseExecutor, never()).startForTask(anySpec(), anyComplete())
    }

    /** Its end asks the reviewers again in the GitHub organization: with none set it is a 409 that costs nothing. */
    @Test
    fun `manualRework with no GitHub organization is a 409, and the running session is not aborted`() {
        val task = qaTask(watermark = t0)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("")

        val refused = assertThrows(IllegalStateException::class.java) { qaCommentReworkService.manualRework(task.id!!, "fix it") }

        assertEquals(GitHubOrgName.NOT_SET, refused.message)
        verify(agentSessionManager, never()).abortSession(task.id!!)
        verify(phaseExecutor, never()).startForTask(anySpec(), anyComplete())
    }

    @Test
    fun `manualRework resets to WAITING_APPROVAL when the session cannot start`() {
        val task = qaTask(watermark = t0)
        task.phaseStatus = PhaseStatus.RUNNING
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        preparesWorktrees()
        `when`(gitExecutor.run(anyOfType(File::class.java), anyStringList())).thenReturn(GitResult(true, 0, "sha"))
        `when`(phaseExecutor.startForTask(anySpec(), anyComplete())).thenReturn(false)

        val started = qaCommentReworkService.manualRework(task.id!!, "fix it")

        assertFalse(started)
        assertEquals(PhaseStatus.WAITING_APPROVAL, task.phaseStatus)
    }

    @Test
    fun `a scoped manual rework prompts only the selected repository`() {
        val task = qaTaskWithTwoRepos()
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        preparesWorktrees()
        `when`(gitExecutor.run(anyOfType(File::class.java), anyStringList())).thenReturn(GitResult(true, 0, "sha"))
        val prompts = mutableListOf<String>()
        `when`(phaseExecutor.startForTask(anySpec(), anyComplete()))
            .thenAnswer {
                prompts += (it.arguments[0] as ExecutionSpec).prompt
                true
            }

        val started = qaCommentReworkService.manualRework(task.id!!, "the listener totals are wrong", listOf("listener"))

        assertTrue(started)
        val prompt = prompts.single()
        assertTrue(prompt.contains("- repo listener"), "the scoped repo is listed: $prompt")
        assertFalse(prompt.contains("- repo backend,"), "the out-of-scope repo is not: $prompt")
        assertEquals("listener", task.reworkRepos)
    }

    @Test
    fun `a manual rework over every repository leaves no scope behind`() {
        val task = qaTaskWithTwoRepos()
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        preparesWorktrees()
        `when`(gitExecutor.run(anyOfType(File::class.java), anyStringList())).thenReturn(GitResult(true, 0, "sha"))
        val prompts = mutableListOf<String>()
        `when`(phaseExecutor.startForTask(anySpec(), anyComplete()))
            .thenAnswer {
                prompts += (it.arguments[0] as ExecutionSpec).prompt
                true
            }

        qaCommentReworkService.manualRework(task.id!!, "both are wrong", listOf("backend", "listener"))

        assertNull(task.reworkRepos)
        assertTrue(prompts.single().contains("- repo backend,"))
        assertTrue(prompts.single().contains("- repo listener"))
    }

    @Test
    fun `a repository that is not on the task is refused and starts nothing`() {
        val task = qaTaskWithTwoRepos()
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))

        assertThrows(IllegalArgumentException::class.java) { qaCommentReworkService.manualRework(task.id!!, "fix", listOf("nope")) }

        verify(phaseExecutor, never()).startForTask(anySpec(), anyComplete())
    }

    @Test
    fun `selecting only repositories with no open pull request is refused with a reason`() {
        val task = qaTaskWithTwoRepos()
        task.repoTargets.first { it.repo == "listener" }.prUrl = null
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))

        val e = assertThrows(IllegalStateException::class.java) { qaCommentReworkService.manualRework(task.id!!, "fix", listOf("listener")) }

        assertTrue(e.message!!.contains("listener"))
        assertNull(task.reworkRepos, "a refused rework leaves no scope behind")
        verify(phaseExecutor, never()).startForTask(anySpec(), anyComplete())
    }

    @Test
    fun `a pull request merged mid-QA is not reworked, and selecting it alone is refused`() {
        val task = qaTaskWithTwoRepos()
        task.repoTargets.first { it.repo == "backend" }.prState = PrState.MERGED.name
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        preparesWorktrees()
        `when`(gitExecutor.run(anyOfType(File::class.java), anyStringList())).thenReturn(GitResult(true, 0, "sha"))
        val prompts = mutableListOf<String>()
        `when`(phaseExecutor.startForTask(anySpec(), anyComplete()))
            .thenAnswer {
                prompts += (it.arguments[0] as ExecutionSpec).prompt
                true
            }

        assertThrows(IllegalStateException::class.java) { qaCommentReworkService.manualRework(task.id!!, "fix", listOf("backend")) }
        qaCommentReworkService.manualRework(task.id!!, "the listener totals are wrong")

        val prompt = prompts.single()
        assertTrue(prompt.contains("- repo listener"), "the open pull request is reworked: $prompt")
        assertFalse(prompt.contains("- repo backend,"), "the merged one is not: $prompt")
    }

    @Test
    fun `a rework that cannot start restores the scope the task had before`() {
        val task = qaTaskWithTwoRepos()
        task.reworkRepos = "backend"
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        preparesWorktrees()
        `when`(gitExecutor.run(anyOfType(File::class.java), anyStringList())).thenReturn(GitResult(true, 0, "sha"))
        // The session manager refuses (e.g. max concurrent sessions reached).
        `when`(phaseExecutor.startForTask(anySpec(), anyComplete())).thenReturn(false)

        val started = qaCommentReworkService.manualRework(task.id!!, "fix the listener", listOf("listener"))

        assertFalse(started)
        assertEquals("backend", task.reworkRepos, "nothing started means nothing changed")
        assertEquals(PhaseStatus.WAITING_APPROVAL, task.phaseStatus)
    }

    // ── Written onto the task as it is ───────────────────────────────────────────
    // Starting a rework reads Jira and prepares a worktree per repository; ending one asks reviewers again, moves the
    // Jira issue and comments on it. Both used to save the copy loaded before all that, writing every field back.

    /**
     * The task as it is by the time the rework writes: another copy of [task], with the same id, phase, status and pull
     * requests. The rework's own load answers [task]; every load after it answers this copy.
     */
    private fun laterCopyOf(task: DeliveryTask): DeliveryTask {
        val copy = DeliveryTask(issueKey = task.issueKey, phases = task.phases, phase = task.phase, phaseStatus = task.phaseStatus)
        setId(copy, task.id!!)
        copy.qaCommentWatermark = task.qaCommentWatermark
        task.repoTargets.forEach {
            copy.repoTargets.add(
                DeliveryRepoTarget(taskId = task.id!!, repo = it.repo, branch = it.branch, prUrl = it.prUrl),
            )
        }
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task), Optional.of(copy))
        return copy
    }

    @Test
    fun `a rework's start lands on the task as it is once the worktrees are ready`() {
        val task = qaTaskWithTwoRepos()
        val fresh = laterCopyOf(task)
        fresh.jiraLabels = "AI"
        preparesWorktrees()
        `when`(gitExecutor.run(anyOfType(File::class.java), anyStringList())).thenReturn(GitResult(true, 0, "sha"))
        `when`(phaseExecutor.startForTask(anySpec(), anyComplete())).thenReturn(true)

        assertTrue(qaCommentReworkService.manualRework(task.id!!, "the listener totals are wrong", listOf("listener")))

        assertEquals("listener", fresh.reworkRepos)
        assertEquals(listOf("the listener totals are wrong"), fresh.feedbackHistory.map { it.comment })
        assertEquals("AI", fresh.jiraLabels)
        verify(taskRepository, never()).save(anyOfType(DeliveryTask::class.java))
    }

    @Test
    fun `a rework that cannot start leaves a status somebody set meanwhile`() {
        val task = qaTask(watermark = t0)
        val fresh = laterCopyOf(task)
        fresh.phaseStatus = PhaseStatus.FAILED
        preparesWorktrees()
        `when`(gitExecutor.run(anyOfType(File::class.java), anyStringList())).thenReturn(GitResult(true, 0, "sha"))
        `when`(phaseExecutor.startForTask(anySpec(), anyComplete())).thenReturn(false)

        assertFalse(qaCommentReworkService.manualRework(task.id!!, "fix it"))

        assertEquals(PhaseStatus.FAILED, fresh.phaseStatus)
        assertNull(fresh.reworkRepos)
        verify(taskRepository, never()).save(anyOfType(DeliveryTask::class.java))
    }

    @Test
    fun `the end of a rework lands on the task as it is once Jira and GitHub are told`() {
        val task = qaTask(watermark = t0)
        task.qaAgentResolution = "PASSED"
        task.qaAgentResolutionAt = t0
        val fresh = laterCopyOf(task)
        fresh.qaAgentResolution = "PASSED"
        fresh.qaAgentResolutionAt = t0
        fresh.jiraLabels = "AI"
        `when`(gitExecutor.run(anyOfType(File::class.java), anyStringList())).thenReturn(GitResult(true, 0, "sha-after"))

        qaCommentReworkService.onReworkComplete(
            task.id!!,
            listOf(QaCommentReworkService.PreparedTarget("backend", "ACME-1-AI", "backend", 42, "sha-before")),
            t1,
        )

        assertEquals(t1, fresh.qaCommentWatermark)
        assertEquals("QUEUED FOR TEST", fresh.jiraStatus)
        assertNull(fresh.qaAgentResolution)
        assertEquals("AI", fresh.jiraLabels)
        verify(taskRepository, never()).save(anyOfType(DeliveryTask::class.java))
    }

    @Test
    fun `the end of a rework leaves a task that is running again as it is`() {
        val task = qaTask(watermark = t0)
        val fresh = laterCopyOf(task)
        fresh.phaseStatus = PhaseStatus.RUNNING
        `when`(agentSessionManager.isSessionActive(task.id!!)).thenReturn(true)
        `when`(gitExecutor.run(anyOfType(File::class.java), anyStringList())).thenReturn(GitResult(true, 0, "sha-before"))

        qaCommentReworkService.onReworkComplete(
            task.id!!,
            listOf(QaCommentReworkService.PreparedTarget("backend", "ACME-1-AI", "backend", 42, "sha-before")),
            t1,
        )

        assertEquals(PhaseStatus.RUNNING, fresh.phaseStatus)
        assertEquals(t1, fresh.qaCommentWatermark)
    }

    /** QA's comment may need the ticket in full: the snapshot the task's phases read, when they read one. */
    @Test
    fun `a QA rework of a task whose phases read the snapshot is pointed at it and may read there`() {
        val task = qaTask(watermark = t0)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        preparesWorktrees()
        `when`(gitExecutor.run(anyOfType(File::class.java), anyStringList())).thenReturn(GitResult(true, 0, "sha"))
        `when`(phaseExecutor.startForTask(anySpec(), anyComplete())).thenReturn(true)
        val snapshot =
            PhaseSnapshot(
                2,
                SnapshotStatus.READY,
                Path
                    .of("/opt/repos/.sources/ACME-1/snap-2"),
                t0,
                null,
            )
        val reading =
            Mockito.mock(SnapshotReadingService::class.java) { call ->
                if (call.method.name == "toRead") snapshot else null
            }
        val withSources =
            QaCommentReworkService(
                taskRepository,
                jiraClient,
                gitHubClient,
                agentSessionManager,
                deliverySettingsResolver,
                workspaceManager,
                gitExecutor,
                TaskJiraStatusService(jiraClient, deliverySettingsResolver),
                noPersonalTokens(),
                troubleRecorder(taskRepository),
                phaseExecutor,
                taskWriter(taskRepository),
                canonicalSourceSettings(),
                DocumentStorageTargets(deliverySettingsResolver),
                reading,
            )

        assertTrue(withSources.manualRework(task.id!!, "the totals are still off"))

        verify(phaseExecutor).startForTask(
            specThat {
                it.readDirs == listOf("/opt/repos/.sources/ACME-1/snap-2") &&
                    it.prompt.contains("TASK SOURCES — everything the portal collected about ACME-1, the task this work belongs to, in snapshot 2") &&
                    it.prompt.contains("- /opt/repos/.sources/ACME-1/snap-2/ticket.md")
            },
            anyComplete(),
        )
    }

    @Test
    fun `a QA rework prompt with no snapshot to read says nothing about one`() {
        val task = DeliveryTask(issueKey = "ACME-1", summary = "s", phase = DeliveryPhase.TESTING)
        val targets = listOf(QaCommentReworkService.PreparedTarget("backend", "ACME-1-AI", "backend", 42, "sha-before"))
        val comments = listOf(JiraComment(author = "qa", created = t1, text = "still broken"))

        assertFalse(qaCommentReworkService.buildQaCommentReworkPrompt(task, targets, comments).contains("TASK SOURCES"))
    }

    /** The QA rework, whole, with tests on and off and with a snapshot to read ([PromptGoldens]). */
    @Test
    fun `the QA rework prompt is the golden one`() {
        val task = DeliveryTask(issueKey = "ACME-668", summary = "Amazon report is missing refunds", phase = DeliveryPhase.TESTING)
        val targets =
            listOf(
                QaCommentReworkService.PreparedTarget("core", "ACME-668-AI-amazon-refunds", "core", 42, "sha-before"),
                QaCommentReworkService.PreparedTarget("accounting", "ACME-668-AI-amazon-refunds", "accounting", null, "sha-before"),
            )
        val comments =
            listOf(
                JiraComment(author = "qa-anna", created = t1, text = "Refund line still positive.\nSee the screenshot."),
                JiraComment(author = null, created = t1, text = "And the totals."),
            )
        val snapshot =
            PhaseSnapshot(
                3,
                SnapshotStatus.READY,
                Path
                    .of("/opt/repos/.sources/ACME-668/snap-3"),
                Instant.parse("2026-10-18T09:00:00Z"),
                null,
            )

        val seed = PromptTemplates.BUILT_IN
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.RUN_TESTS_IN_SESSIONS, true)).thenReturn(true)
        PromptGoldens.assertGolden(
            "side/qa-rework/tests-on",
            qaCommentReworkService.buildQaCommentReworkPrompt(task, targets, comments, templates = seed),
        )
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.RUN_TESTS_IN_SESSIONS, true)).thenReturn(false)
        PromptGoldens.assertGolden(
            "side/qa-rework/tests-off-snapshot",
            qaCommentReworkService.buildQaCommentReworkPrompt(task, targets, comments, snapshot, seed),
        )
    }

    @Test
    fun `the QA rework prompt builds and lints instead of running the tests when those are left to CI`() {
        val task = DeliveryTask(issueKey = "ACME-1", summary = "s", phase = DeliveryPhase.TESTING)
        val targets = listOf(QaCommentReworkService.PreparedTarget("backend", "ACME-1-AI", "backend", 42, "sha-before"))
        val comments = listOf(JiraComment(author = "qa", created = t1, text = "still broken"))

        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.RUN_TESTS_IN_SESSIONS, true)).thenReturn(true)
        val on = qaCommentReworkService.buildQaCommentReworkPrompt(task, targets, comments)
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.RUN_TESTS_IN_SESSIONS, true)).thenReturn(false)
        val off = qaCommentReworkService.buildQaCommentReworkPrompt(task, targets, comments)

        assertTrue(on.contains("- Run that repo's tests and linter."), on)
        assertFalse(on.contains("TESTS ARE LEFT TO CI"), on)
        assertTrue(off.contains("- Build what you changed and run that repo's linter — do not write or run tests; CI runs them."), off)
        // No storage target is named in this test's settings: the portal keeps the documents, and the prompt says so.
        assertTrue(off.endsWith(PhasePromptBuilder.codeSessionPolicies(runTests = false, documentsOnBranch = false)), off)
    }
}
