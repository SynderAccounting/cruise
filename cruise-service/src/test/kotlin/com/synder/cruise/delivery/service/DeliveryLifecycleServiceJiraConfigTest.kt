package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.JiraStep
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
import com.synder.cruise.notifications.jiraNotifier
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.sources.collector.service.SourceCollectorService
import java.io.File
import java.util.UUID
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DeliveryLifecycleServiceJiraConfigTest {
    @Mock lateinit var taskRepository: DeliveryTaskRepository

    @Mock lateinit var insightRepository: DeliveryInsightRepository

    @Mock lateinit var jiraClient: JiraClient

    @Mock lateinit var credentialResolver: CredentialResolver

    @Mock lateinit var deliverySettingsResolver: DeliverySettingsResolver

    @Mock lateinit var workspaceManager: SessionWorkspaceManager

    @TempDir lateinit var reposDir: File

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
                // Real helper over the same mocks — the transitions these tests assert on still go through it.
                taskJiraStatusService = TaskJiraStatusService(jiraClient, deliverySettingsResolver),
                taskGitHubTroubleService = troubleRecorder(taskRepository),
                gitExecutor = GitExecutor(),
                phaseDocuments = Mockito.mock(PhaseDocumentWorkspace::class.java),
                documentStore = Mockito.mock(PhaseDocumentStore::class.java),
                storageTargets = Mockito.mock(DocumentStorageTargets::class.java),
                sourceCollectorService = Mockito.mock(SourceCollectorService::class.java),
                notifierService = jiraNotifier(jiraClient, deliverySettingsResolver, taskLogSpy(taskRepository)),
                taskLog = TaskLog(taskRepository),
            )
        // A project that named its statuses and its label, with transitions enabled.
        TestWorkflow.named(deliverySettingsResolver)
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.JIRA_AI_LABEL, "")).thenReturn("AI")
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)).thenReturn(true)
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.APPROVAL_THRESHOLD, 2)).thenReturn(2)
        // Real directories for the implement.md lookups — the mock would hand back null and File(null, …) NPEs.
        `when`(workspaceManager.sessionDir(anyString(), anyString())).thenAnswer { File(reposDir, it.arguments[0] as String) }
    }

    // ── Helpers ──────────────────────────────────────────────────────────────────

    private fun taskInPhase(
        phase: DeliveryPhase,
        issueKey: String = "ACME-1",
    ): DeliveryTask {
        val task = DeliveryTask(issueKey = issueKey, phase = phase)
        val f = BaseEntity::class.java.getDeclaredField("id")
        f.isAccessible = true
        f.set(task, UUID.randomUUID())
        return task
    }

    /** [task]'s log as its row holds it: what a session's completion reads. */
    private fun storedLog(
        task: DeliveryTask,
        log: String,
    ) {
        `when`(taskRepository.logOf(task.id!!)).thenReturn(log)
    }

    private fun targetFor(task: DeliveryTask): DeliveryRepoTarget =
        DeliveryRepoTarget(taskId = task.id!!, repo = "backend", branch = "ACME-1-AI-test")

    /**
     * A multi-repo task: one target per argument, named "backend" then "listener" in order, each carrying the
     * given PR URL (null = no PR) and approval count.
     */
    private fun taskWithPrs(vararg prToApprovals: Pair<String?, Int>): DeliveryTask {
        val task = taskInPhase(DeliveryPhase.IMPLEMENT, issueKey = "ACME-10")
        val names = listOf("backend", "listener")
        prToApprovals.forEachIndexed { i, (prUrl, approvals) ->
            val repo = names.getOrElse(i) { "repo$i" }
            task.repoTargets.add(
                DeliveryRepoTarget(
                    taskId = task.id!!,
                    repo = repo,
                    branch = "ACME-10-AI-test",
                    prUrl = prUrl,
                    approvalCount = approvals,
                ),
            )
        }
        return task
    }

    // ── RESEARCH phase (onPhaseStart) ─────────────────────────────────────────────

    @Test
    fun `workStart — the issue moves to the status the project named`() {
        val task = taskInPhase(DeliveryPhase.RESEARCH)
        task.currentRepoIndex = 0
        val target = targetFor(task)
        // git pull will fail (no dir) — that's fine; transitionSafe is the behaviour under test

        deliveryLifecycleService.onPhaseStart(task, target)

        verify(jiraClient).transitionToStatus("ACME-1", "In Progress")
    }

    @Test
    fun `work start adds the label the project named`() {
        val task = taskInPhase(DeliveryPhase.RESEARCH)
        task.currentRepoIndex = 0
        val target = targetFor(task)

        deliveryLifecycleService.onPhaseStart(task, target)

        verify(jiraClient).addLabel("ACME-1", "AI")
    }

    /** Workflows differ between organizations: nothing stands in for a status the project did not name. */
    @Test
    fun `a project that named no status for the start of work has its issue left where it is`() {
        TestWorkflow.named(deliverySettingsResolver, task = TestWorkflow.TASK_STATUSES - JiraStep.WORK_START)
        val task = taskInPhase(DeliveryPhase.RESEARCH)
        task.currentRepoIndex = 0

        deliveryLifecycleService.onPhaseStart(task, targetFor(task))

        verify(jiraClient, never()).transitionToStatus(anyString(), anyString())
        Assertions
            .assertNull(task.jiraTransitionError, "a step with no status is not a failed move")
    }

    @Test
    fun `a project that named no label has none added`() {
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.JIRA_AI_LABEL, "")).thenReturn("")
        val task = taskInPhase(DeliveryPhase.RESEARCH)
        task.currentRepoIndex = 0

        deliveryLifecycleService.onPhaseStart(task, targetFor(task))

        verify(jiraClient, never()).addLabel(anyString(), anyString())
    }

    @Test
    fun `a project that named no review-ready status keeps its issue where it is on approval`() {
        TestWorkflow.named(deliverySettingsResolver, task = TestWorkflow.TASK_STATUSES - JiraStep.REVIEW_READY)
        val task = taskWithPrs("https://github.com/Org/backend/pull/1" to 2)
        task.phase = DeliveryPhase.REVIEW
        task.phases = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT"

        deliveryLifecycleService.onReviewApprovedByOperator(task)
        deliveryLifecycleService.onReviewApprovedByAutopilot(task)

        verify(jiraClient, never()).transitionToStatus(anyString(), anyString())
    }

    @Test
    fun `a project that named no done status has a done task's issue neither moved nor commented`() {
        TestWorkflow.named(deliverySettingsResolver, task = TestWorkflow.TASK_STATUSES - JiraStep.DONE)
        val task = taskInPhase(DeliveryPhase.DONE)
        task.jiraStatus = "In Testing"

        deliveryLifecycleService.onTaskDone(task)

        verify(jiraClient, never()).transitionToStatus(anyString(), anyString())
        verify(jiraClient, never()).addMultilineCommentWithMentions(anyString(), anyString(), anyList())
    }

    @Test
    fun `jira-ai-label=bot — addLabel uses 'bot'`() {
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.JIRA_AI_LABEL, "")).thenReturn("bot")

        val task = taskInPhase(DeliveryPhase.RESEARCH)
        task.currentRepoIndex = 0
        val target = targetFor(task)

        deliveryLifecycleService.onPhaseStart(task, target)

        verify(jiraClient).addLabel("ACME-1", "bot")
    }

    @Test
    fun `auto-jira-transitions-enabled=false — no transitionToStatus on workStart`() {
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)).thenReturn(false)

        val task = taskInPhase(DeliveryPhase.RESEARCH)
        task.currentRepoIndex = 0
        val target = targetFor(task)

        deliveryLifecycleService.onPhaseStart(task, target)

        verify(jiraClient, never()).transitionToStatus(ArgumentMatchers.anyString(), ArgumentMatchers.anyString())
        verify(jiraClient, never()).addLabel(ArgumentMatchers.anyString(), ArgumentMatchers.anyString())
    }

    @Test
    fun `workStart fires on the first phase even when RESEARCH is skipped`() {
        val task = taskInPhase(DeliveryPhase.PLAN)
        task.phases = "PLAN,IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT"
        task.currentRepoIndex = 0
        val target = targetFor(task)
        deliveryLifecycleService.onPhaseStart(task, target)
        verify(jiraClient).transitionToStatus("ACME-1", "In Progress")
    }

    @Test
    fun `a task with no QA phases never goes to reviewReady`() {
        val task = taskWithPrs("https://github.com/Org/backend/pull/1" to 2)
        task.phase = DeliveryPhase.REVIEW
        task.phases = "IMPLEMENT,REVIEW"

        deliveryLifecycleService.onReviewApprovedByOperator(task)

        verify(jiraClient, never()).transitionToStatus(anyString(), anyString())
    }

    @Test
    fun `a task with QA phases still goes to reviewReady when the operator approves`() {
        val task = taskWithPrs("https://github.com/Org/backend/pull/1" to 2)
        task.phase = DeliveryPhase.REVIEW
        task.phases = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT"

        deliveryLifecycleService.onReviewApprovedByOperator(task)

        verify(jiraClient).transitionToStatus("ACME-10", "QUEUED FOR TEST")
    }

    /** The autopilot's own move only ever moved the issue under the auto-transitions switch; its hand-over keeps to that. */
    @Test
    fun `the autopilot's hand-over takes the issue to reviewReady while auto-transitions are on`() {
        val task = taskWithPrs("https://github.com/Org/backend/pull/1" to 2)
        task.phase = DeliveryPhase.PREPARATION
        task.phases = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT"

        deliveryLifecycleService.onReviewApprovedByAutopilot(task)

        verify(jiraClient).transitionToStatus("ACME-10", "QUEUED FOR TEST")
    }

    @Test
    fun `the autopilot's hand-over leaves the issue where it is while auto-transitions are off`() {
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)).thenReturn(false)
        val task = taskWithPrs("https://github.com/Org/backend/pull/1" to 2)
        task.phase = DeliveryPhase.PREPARATION
        task.phases = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT"

        deliveryLifecycleService.onReviewApprovedByAutopilot(task)

        verify(jiraClient, never()).transitionToStatus(anyString(), anyString())
    }

    // ── Who moved it to the done status ──────────────────────────────────────────

    /**
     * Every Jira move the portal makes is under the shared account, so the issue history reads "austin-bot
     * changed Status IN TEST → MERGE TO PROD" with no trace of the person who approved the QA phase. The
     * comment is what puts the name back — Jira cannot attribute the transition itself without that person's
     * own token, which the portal deliberately does not use.
     */
    @Test
    fun `reaching DONE says in the ticket who approved it`() {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("kate@acme.example", "n/a", emptyList())
        try {
            val task = taskInPhase(DeliveryPhase.DONE, issueKey = "ACME-758")
            task.jiraStatus = "In Testing"

            deliveryLifecycleService.onTaskDone(task)

            verify(jiraClient).transitionToStatus("ACME-758", "MERGE TO PROD")
            val comment = ArgumentCaptor.forClass(String::class.java)
            // Kotlin sees eq()'s null return as a violation of the non-null parameter — coalesce, as the other
            // Mockito helpers in this codebase do; the matcher is already registered by the call itself.
            verify(
                jiraClient,
            ).addMultilineCommentWithMentions(ArgumentMatchers.eq("ACME-758") ?: "ACME-758", comment.capture() ?: "", anyList())
            Assertions.assertTrue(
                comment.value.contains("QA approved by kate@acme.example") && comment.value.contains("MERGE TO PROD"),
                "this task has QA phases, so the comment names QA, the person and the status: ${comment.value}",
            )
        } finally {
            SecurityContextHolder.clearContext()
        }
    }

    @Test
    fun `a task closed without QA is not reported as QA-approved`() {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("kate@acme.example", "n/a", emptyList())
        try {
            val task = taskInPhase(DeliveryPhase.DONE, issueKey = "ACME-759")
            task.phases = "IMPLEMENT,REVIEW"
            task.jiraStatus = "In Review"

            deliveryLifecycleService.onTaskDone(task)

            val comment = ArgumentCaptor.forClass(String::class.java)
            verify(
                jiraClient,
            ).addMultilineCommentWithMentions(ArgumentMatchers.eq("ACME-759") ?: "ACME-759", comment.capture() ?: "", anyList())
            Assertions.assertTrue(
                comment.value.contains("Review approved by kate@acme.example"),
                "no QA ran, so the ticket must not claim one did: ${comment.value}",
            )
            Assertions.assertFalse(
                comment.value.contains("QA approved"),
                "the old wording must be gone: ${comment.value}",
            )
        } finally {
            SecurityContextHolder.clearContext()
        }
    }

    /** A QA person's Approve a QA agent pressed for them: the ticket names the person, and the agent only as the way it came. */
    @Test
    fun `a relayed approval is credited in the ticket to the person, via the agent that made the call`() {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("qa-bot", "n/a", emptyList())
        try {
            val task = taskInPhase(DeliveryPhase.DONE, issueKey = "ACME-760")
            task.jiraStatus = "In Testing"

            deliveryLifecycleService.onTaskDone(task, approvedBy = "Anna Tester (anna@acme.example) via QA agent qa-bot")

            val comment = ArgumentCaptor.forClass(String::class.java)
            verify(
                jiraClient,
            ).addMultilineCommentWithMentions(ArgumentMatchers.eq("ACME-760") ?: "ACME-760", comment.capture() ?: "", anyList())
            Assertions.assertTrue(
                comment.value.contains("QA approved by Anna Tester (anna@acme.example) via QA agent qa-bot on the delivery portal"),
                "the person who decided, not the agent's name alone: ${comment.value}",
            )
        } finally {
            SecurityContextHolder.clearContext()
        }
    }

    // ── Close as done ────────────────────────────────────────────────────────────

    @Test
    fun `a task closed as done has its issue moved to the done status, with who closed it and why in the ticket`() {
        val task = taskInPhase(DeliveryPhase.DONE, issueKey = "ACME-761")
        task.jiraStatus = "In Progress"

        val notMoved =
            deliveryLifecycleService.onClosedAsDone(
                task,
                "Closed as done at Implement by kate@acme.example: done by hand",
                moveJira = true,
            )

        assertNull(notMoved)
        verify(jiraClient).transitionToStatus("ACME-761", "MERGE TO PROD")
        verify(jiraClient).addMultilineCommentWithMentions(
            "ACME-761",
            "${DeliveryBotComment.MARKER}: Closed as done at Implement by kate@acme.example: done by hand — status In Progress → MERGE TO PROD.",
            emptyList(),
        )
        assertEquals("MERGE TO PROD", task.jiraStatus)
    }

    @Test
    fun `a task closed as done in a project with no done status is told why its issue stays`() {
        TestWorkflow.named(deliverySettingsResolver, task = TestWorkflow.TASK_STATUSES - JiraStep.DONE)
        val task = taskInPhase(DeliveryPhase.DONE, issueKey = "ACME-762")

        val notMoved = deliveryLifecycleService.onClosedAsDone(task, "Closed as done at Review by kate@acme.example: done", moveJira = true)

        assertTrue(notMoved!!.contains("names no Done status"), notMoved)
        verify(jiraClient, never()).transitionToStatus(anyString(), anyString())
        verify(jiraClient, never()).addMultilineCommentWithMentions(anyString(), anyString(), anyList())
    }

    @Test
    fun `a task closed as done without moving Jira leaves the issue alone`() {
        val task = taskInPhase(DeliveryPhase.DONE, issueKey = "ACME-763")

        assertNull(deliveryLifecycleService.onClosedAsDone(task, "Closed as done at Review by kate@acme.example: done", moveJira = false))
        verify(jiraClient, never()).transitionToStatus(anyString(), anyString())
        verify(jiraClient, never()).addMultilineCommentWithMentions(anyString(), anyString(), anyList())
    }

    @Test
    fun `a task closed as done while auto transitions are off is told so`() {
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)).thenReturn(false)
        val task = taskInPhase(DeliveryPhase.DONE, issueKey = "ACME-764")

        val notMoved = deliveryLifecycleService.onClosedAsDone(task, "Closed as done at Review by kate@acme.example: done", moveJira = true)

        assertTrue(notMoved!!.contains("Auto Jira transitions is off"), notMoved)
        verify(jiraClient, never()).transitionToStatus(anyString(), anyString())
    }

    @Test
    fun `no comment when the portal did not move the issue`() {
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)).thenReturn(false)
        val task = taskInPhase(DeliveryPhase.DONE, issueKey = "ACME-758")

        deliveryLifecycleService.onTaskDone(task)

        verify(jiraClient, never()).addMultilineCommentWithMentions(anyString(), anyString(), anyList())
    }

    // ── Who was asked to review, per pull request ────────────────────────────────

    /** The session's log mentions other repositories' pull requests too: only this target's own is its pull request. */
    @Test
    fun `IMPLEMENT does not take another repository's pull request for its own`() {
        val task = taskInPhase(DeliveryPhase.IMPLEMENT)
        val target = targetFor(task)
        task.repoTargets.add(target)
        storedLog(
            task,
            DeliveryLifecycleService.sessionStartMarker("backend", DeliveryPhase.IMPLEMENT) +
                "\nread the sibling's https://github.com/org/accounting/pull/9 for context\n",
        )

        deliveryLifecycleService.onTargetComplete(task, target)

        assertNull(target.prUrl)
    }

    @Test
    fun `a different pull request clears the record of who was asked`() {
        val task = taskInPhase(DeliveryPhase.IMPLEMENT)
        val target = targetFor(task)
        target.prUrl = "https://github.com/org/backend/pull/1"
        target.reviewersRequested = "alice"
        task.repoTargets.add(target)
        storedLog(
            task,
            DeliveryLifecycleService.sessionStartMarker("backend", DeliveryPhase.IMPLEMENT) +
                "\nopened https://github.com/org/backend/pull/2\n",
        )

        deliveryLifecycleService.onTargetComplete(task, target)

        assertEquals("https://github.com/org/backend/pull/2", target.prUrl)
        assertNull(target.reviewersRequested)
    }

    @Test
    fun `a different pull request forgets what the card knew about the old one`() {
        val task = taskInPhase(DeliveryPhase.IMPLEMENT)
        val target = targetFor(task)
        target.prUrl = "https://github.com/org/backend/pull/1"
        target.prState = "MERGED"
        target.prConflicts = true
        target.prUnresolvedThreads = 4
        target.prCiState = "FAILURE"
        task.repoTargets.add(target)
        storedLog(
            task,
            DeliveryLifecycleService.sessionStartMarker("backend", DeliveryPhase.IMPLEMENT) +
                "\nopened https://github.com/org/backend/pull/2\n",
        )

        deliveryLifecycleService.onTargetComplete(task, target)

        assertEquals("https://github.com/org/backend/pull/2", target.prUrl)
        assertNull(target.prState)
        assertNull(target.prConflicts)
        assertNull(target.prUnresolvedThreads)
        assertNull(target.prCiState)
    }

    @Test
    fun `the same pull request keeps the record — a re-run must not re-ask the approvers`() {
        val task = taskInPhase(DeliveryPhase.IMPLEMENT)
        val target = targetFor(task)
        target.prUrl = "https://github.com/org/backend/pull/1"
        target.reviewersRequested = "alice"
        task.repoTargets.add(target)
        storedLog(
            task,
            DeliveryLifecycleService.sessionStartMarker("backend", DeliveryPhase.IMPLEMENT) +
                "\nstill https://github.com/org/backend/pull/1\n",
        )

        deliveryLifecycleService.onTargetComplete(task, target)

        assertEquals("alice", target.reviewersRequested)
    }

    @Test
    fun `a different pull request takes the agent's review summary with it`() {
        val task = taskInPhase(DeliveryPhase.IMPLEMENT)
        val target = targetFor(task)
        target.prUrl = "https://github.com/org/backend/pull/1"
        target.reviewDocFromAgent = true
        task.repoTargets.add(target)
        storedLog(
            task,
            DeliveryLifecycleService.sessionStartMarker("backend", DeliveryPhase.IMPLEMENT) +
                "\nopened https://github.com/org/backend/pull/2\n",
        )

        deliveryLifecycleService.onTargetComplete(task, target)

        assertFalse(target.reviewDocFromAgent)
    }

    @Test
    fun `the same pull request keeps the agent's review summary`() {
        val task = taskInPhase(DeliveryPhase.IMPLEMENT)
        val target = targetFor(task)
        target.prUrl = "https://github.com/org/backend/pull/1"
        target.reviewDocFromAgent = true
        task.repoTargets.add(target)
        storedLog(
            task,
            DeliveryLifecycleService.sessionStartMarker("backend", DeliveryPhase.IMPLEMENT) +
                "\nstill https://github.com/org/backend/pull/1\n",
        )

        deliveryLifecycleService.onTargetComplete(task, target)

        assertTrue(target.reviewDocFromAgent)
    }
}
