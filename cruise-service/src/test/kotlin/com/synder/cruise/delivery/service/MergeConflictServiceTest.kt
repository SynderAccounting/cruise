package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.docs.DocumentStorageTargets
import com.synder.cruise.delivery.domain.DeliveryFeedback
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.dto.AgentFeedback
import com.synder.cruise.delivery.dto.FeedbackSource
import com.synder.cruise.delivery.execution.ExecutionSpec
import com.synder.cruise.delivery.execution.PhaseExecutor
import com.synder.cruise.delivery.external.service.ExecutorChoice
import com.synder.cruise.delivery.external.service.ExternalAgentDispatchService
import com.synder.cruise.delivery.external.service.PhaseExecutorPolicyService
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.github.GitHubPr
import com.synder.cruise.shared.exception.NotFoundException
import com.synder.cruise.shared.jpa.BaseEntity
import java.time.Instant
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

@Suppress("UNCHECKED_CAST")
private fun <T> anyOfType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

@Suppress("UNCHECKED_CAST")
private fun anySessionCallback(): ((UUID, Boolean) -> Unit)? = ArgumentMatchers.any(Function2::class.java) as? ((UUID, Boolean) -> Unit)

class MergeConflictServiceTest {
    private val taskRepository = mock(DeliveryTaskRepository::class.java)
    private val gitHubClient = mock(GitHubClient::class.java)
    private val reviewMonitor = mock(PrReviewMonitorService::class.java)
    private val settings = mock(DeliverySettingsResolver::class.java)
    private val sessions = mock(AgentSessionManager::class.java)
    private val external = mock(ExternalAgentDispatchService::class.java)
    private val policy = mock(PhaseExecutorPolicyService::class.java)
    private val phaseExecutor = mock(PhaseExecutor::class.java)
    private val sideSink = mock(SessionSink::class.java)
    private val taskLog = taskLogSpy(taskRepository)
    private val service =
        MergeConflictService(
            taskRepository = taskRepository,
            prReviewMonitorService = reviewMonitor,
            prStatusReader = PrStatusReader(gitHubClient),
            deliverySettingsResolver = settings,
            agentSessionManager = sessions,
            externalAgentDispatchService = external,
            phaseExecutorPolicyService = policy,
            phaseExecutor = phaseExecutor,
            taskGitHubIdentityService = noPersonalTokens(),
            taskLog = taskLog,
            taskWriter = taskWriter(taskRepository),
            storageTargets = DocumentStorageTargets(settings),
        )

    @BeforeEach
    fun setUp() {
        `when`(settings.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("Org")
        `when`(settings.getString(DeliverySettingKeys.BASE_BRANCH, "")).thenReturn("production")
        `when`(settings.getBoolean(DeliverySettingKeys.RUN_TESTS_IN_SESSIONS, true)).thenReturn(true)
        `when`(policy.reviewReworkExecutor(anyOfType(DeliveryTask::class.java), ArgumentMatchers.any())).thenReturn(ExecutorChoice.LOCAL)
        `when`(reviewMonitor.prepareWorkspace(anyString(), anyString())).thenReturn("core")
        `when`(sessions.sideSessionSink(anyOfType(UUID::class.java), ArgumentMatchers.any())).thenReturn(sideSink)
    }

    private fun task(
        phase: DeliveryPhase = DeliveryPhase.REVIEW,
        status: PhaseStatus = PhaseStatus.WAITING_APPROVAL,
        prUrl: String? = "https://github.com/Org/core/pull/7",
    ): DeliveryTask {
        val task = DeliveryTask(issueKey = "ACME-1", summary = "s", phase = phase, phaseStatus = status)
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(task, UUID.randomUUID())
        task.repoTargets.add(DeliveryRepoTarget(taskId = task.id!!, repo = "core", branch = "ACME-1-AI-x", prUrl = prUrl))
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        return task
    }

    /** What the live read of the pull request answers — null when GitHub could not be read. */
    private fun githubSays(pr: GitHubPr?) {
        `when`(
            reviewMonitor.readPr(
                anyOfType(DeliveryTask::class.java),
                anyOfType(DeliveryRepoTarget::class.java),
                anyInt(),
                anyString(),
                ArgumentMatchers.any(),
            ),
        ).thenReturn(pr)
    }

    private fun pr(
        mergeable: Boolean?,
        state: String = "open",
        merged: Boolean = false,
        baseRef: String = "production",
    ) = GitHubPr(
        number = 7,
        title = "t",
        state = state,
        headRef = "ACME-1-AI-x",
        baseRef = baseRef,
        user = "dev",
        assignees = emptyList(),
        mergeable = mergeable,
        merged = merged,
    )

    /** What the service handed the executor: the session's spec, its sink, and the callback it wants on every end. */
    private class Handed {
        var spec: ExecutionSpec? = null
        var sink: SessionSink? = null
        var onDone: ((UUID, Boolean) -> Unit)? = null
    }

    private fun captureSession(started: Boolean = true): Handed {
        val handed = Handed()
        `when`(
            phaseExecutor.startWithSink(
                anyOfType(ExecutionSpec::class.java),
                anyOfType(SessionSink::class.java),
                ArgumentMatchers.any(),
                anySessionCallback(),
            ),
        ).thenAnswer {
            handed.spec = it.getArgument(0)
            handed.sink = it.getArgument(1)
            handed.onDone = it.getArgument(3)
            started
        }
        return handed
    }

    private fun verifyNoSession() =
        verify(phaseExecutor, never()).startWithSink(
            anyOfType(ExecutionSpec::class.java),
            anyOfType(SessionSink::class.java),
            ArgumentMatchers.any(),
            anySessionCallback(),
        )

    private fun agentRounds(): MutableList<Pair<AgentFeedback, String?>> {
        `when`(policy.reviewReworkExecutor(anyOfType(DeliveryTask::class.java), ArgumentMatchers.any()))
            .thenReturn(ExecutorChoice(external = true, agentName = "bot-1"))
        val rounds = mutableListOf<Pair<AgentFeedback, String?>>()
        `when`(
            external.dispatchReviewRound(
                anyOfType(DeliveryTask::class.java),
                anyString(),
                anyString(),
                anyOfType(AgentFeedback::class.java),
                ArgumentMatchers.any(),
                ArgumentMatchers.any(),
            ),
        ).thenAnswer {
            rounds += (it.arguments[3] as AgentFeedback) to (it.arguments[4] as String?)
            null
        }
        return rounds
    }

    @Test
    fun `an unknown task is not found`() {
        assertThrows(NotFoundException::class.java) { service.start(UUID.randomUUID(), "core") }
    }

    @Test
    fun `a done task has nothing to merge into`() {
        val t = task(phase = DeliveryPhase.DONE)

        val e = assertThrows(IllegalStateException::class.java) { service.start(t.id!!, "core") }

        assertThat(e.message).contains("done")
    }

    @Test
    fun `a repository the task does not have is a bad request`() {
        val t = task()

        assertThrows(IllegalArgumentException::class.java) { service.start(t.id!!, "listener") }
    }

    @Test
    fun `a repository without a pull request is refused`() {
        val t = task(prUrl = null)

        assertThrows(IllegalStateException::class.java) { service.start(t.id!!, "core") }
    }

    @Test
    fun `nothing starts while something else runs on the task`() {
        val t = task(status = PhaseStatus.RUNNING)

        assertThrows(IllegalStateException::class.java) { service.start(t.id!!, "core") }

        verifyNoSession()
    }

    @Test
    fun `a pull request GitHub cannot read is refused, and nothing starts`() {
        val t = task()
        githubSays(null)

        val e = assertThrows(IllegalStateException::class.java) { service.start(t.id!!, "core") }

        assertThat(e.message).contains("Could not read core PR #7")
        verifyNoSession()
    }

    @Test
    fun `a merged pull request is refused, and the card learns it is merged`() {
        val t = task()
        githubSays(pr(mergeable = null, state = "closed", merged = true))

        assertThrows(IllegalStateException::class.java) { service.start(t.id!!, "core") }

        assertThat(t.repoTargets.single().prState).isEqualTo("MERGED")
        verifyNoSession()
    }

    @Test
    fun `a pull request aimed at another base is refused - merging the base branch would not clear its conflicts`() {
        val t = task()
        githubSays(pr(mergeable = false, baseRef = "release-9"))

        val e = assertThrows(IllegalStateException::class.java) { service.start(t.id!!, "core") }

        assertThat(e.message).contains("release-9", "production")
        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        verifyNoSession()
    }

    @Test
    fun `no conflicts any more - nothing starts and the card is updated`() {
        val t = task()
        githubSays(pr(mergeable = true))

        val outcome = service.start(t.id!!, "core")

        assertThat(outcome.started).isFalse()
        assertThat(outcome.message).contains("No conflicts")
        assertThat(t.repoTargets.single().prConflicts).isFalse()
        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        verifyNoSession()
    }

    @Test
    fun `a second press while GitHub was being asked is refused - the first merge owns the task`() {
        val t = task()
        `when`(
            reviewMonitor.readPr(
                anyOfType(DeliveryTask::class.java),
                anyOfType(DeliveryRepoTarget::class.java),
                anyInt(),
                anyString(),
                ArgumentMatchers.any(),
            ),
        ).thenAnswer {
            t.phaseStatus = PhaseStatus.RUNNING // the other press launched meanwhile
            pr(mergeable = false)
        }

        assertThrows(IllegalStateException::class.java) { service.start(t.id!!, "core") }

        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.RUNNING)
        verifyNoSession()
    }

    @Test
    fun `a local session merges on the task branch, and its sink leaves the status to the merge`() {
        val t = task()
        githubSays(pr(mergeable = false))
        val handed = captureSession()

        val outcome = service.start(t.id!!, "core")

        assertThat(outcome.started).isTrue()
        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.RUNNING)
        // The activity stamp goes with the line: the idle watchdog measures from it, and the last output may be days old.
        assertThat(taskLog.activityAppendsTo(t)).containsExactly("\n--- Merge conflicts: merging production into ACME-1-AI-x (core) ---\n")
        val sent = handed.spec!!
        assertThat(sent.kind).isEqualTo(ExecutionKind.REVIEW_REWORK)
        assertThat(sent.branch).isEqualTo("ACME-1-AI-x")
        assertThat(sent.workingDir).isEqualTo("core")
        assertThat(sent.prompt).contains("git merge origin/production")
        assertThat(sent.returnStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        assertThat(handed.sink).isSameAs(sideSink)
        verify(sessions).sideSessionSink(t.id!!, "core")
    }

    /** Lost to a restart, a merge pressed on a phase not run yet must leave it not run yet — never waiting for approval. */
    @Test
    fun `a merge records the status it borrowed, whatever it was`() {
        val t = task(status = PhaseStatus.PENDING)
        githubSays(pr(mergeable = false))
        val handed = captureSession()

        service.start(t.id!!, "core")

        assertThat(handed.spec!!.returnStatus).isEqualTo(PhaseStatus.PENDING)
    }

    @Test
    fun `GitHub still working mergeability out is no reason to wait`() {
        val t = task()
        githubSays(pr(mergeable = null))
        val handed = captureSession()

        assertThat(service.start(t.id!!, "core").started).isTrue()
        assertThat(handed.spec).isNotNull()
    }

    @Test
    fun `a session that cannot start gives the task its status back`() {
        val t = task()
        githubSays(pr(mergeable = false))
        captureSession(started = false)

        val e = assertThrows(IllegalStateException::class.java) { service.start(t.id!!, "core") }

        assertThat(e.message).contains("no free session slot, or a session is already running for ${t.issueKey}")
        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
    }

    /** Session limits: refused for want of a slot, the answer names the limit — the organization's own here. */
    @Test
    fun `a session refused for want of a slot says which limit refused it`() {
        val t = task()
        githubSays(pr(mergeable = false))
        captureSession(started = false)
        `when`(sessions.slotRefusal()).thenReturn(NoFreeSessionSlot(1, organization = true))

        val e = assertThrows(IllegalStateException::class.java) { service.start(t.id!!, "core") }

        assertThat(e.message).contains("no free session slot: your organization's 1 concurrent session is in use")
        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
    }

    /** A merge the launch gate refuses — the project's Claude subscription paused — is a 409 with its reason. */
    @Test
    fun `a merge the launch gate refuses gives the task its status back, and says why`() {
        val t = task()
        githubSays(pr(mergeable = false))
        doThrow(
            LocalSessionRefused("Claude's usage limit was reached — Backend's queue is paused until a manager resumes it or replaces the token"),
        ).`when`(sessions).checkLaunch(t.id!!, "REVIEW", false)

        val e = assertThrows(LocalSessionRefused::class.java) { service.start(t.id!!, "core") }

        assertThat(
            e.message,
        ).isEqualTo("Claude's usage limit was reached — Backend's queue is paused until a manager resumes it or replaces the token")
        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        assertThat(
            taskLog.textAppendedTo(t),
        ).contains("did not start", "Claude's usage limit was reached — Backend's queue is paused until a manager resumes it or replaces the token")
        verify(reviewMonitor, never()).prepareWorkspace(anyString(), anyString())
        verifyNoSession()
    }

    @Test
    fun `a workspace that cannot be prepared gives the task its status back, and says why`() {
        val t = task()
        githubSays(pr(mergeable = false))
        `when`(reviewMonitor.prepareWorkspace(anyString(), anyString())).thenThrow(RuntimeException("git worktree add failed: disk full"))

        val e = assertThrows(IllegalStateException::class.java) { service.start(t.id!!, "core") }

        assertThat(e.message).contains("disk full")
        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        assertThat(taskLog.textAppendedTo(t)).contains("did not start", "disk full")
        verifyNoSession()
    }

    @Test
    fun `a session that took the task meanwhile keeps the merge out of its workspace`() {
        val t = task()
        githubSays(pr(mergeable = false))
        // Another session shows up only once this merge has marked the task RUNNING: the last moment to notice it.
        `when`(sessions.isSessionActive(t.id!!)).thenAnswer { t.phaseStatus == PhaseStatus.RUNNING }
        `when`(sessions.isBusy(t.id!!)).thenAnswer { t.phaseStatus == PhaseStatus.RUNNING }

        assertThrows(IllegalStateException::class.java) { service.start(t.id!!, "core") }

        verify(reviewMonitor, never()).prepareWorkspace(anyString(), anyString())
        verifyNoSession()
    }

    /** A start takes the task's slot first and writes RUNNING after: in between, only the slot says the task is taken. */
    @Test
    fun `nothing starts while a start holds the task's slot, even before it has set the task running`() {
        val t = task()
        githubSays(pr(mergeable = false))
        `when`(sessions.isBusy(t.id!!)).thenReturn(true)

        val e = assertThrows(IllegalStateException::class.java) { service.start(t.id!!, "core") }

        assertThat(e.message).contains("already running")
        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        assertThat(taskLog.textAppendedTo(t)).doesNotContain("Merge conflicts")
        verify(reviewMonitor, never()).prepareWorkspace(anyString(), anyString())
        verifyNoSession()
    }

    @Test
    fun `a start that took the task's slot while the merge got ready keeps the merge out of its workspace`() {
        val t = task()
        githubSays(pr(mergeable = false))
        // Free for both checks before the merge marks the task RUNNING; taken by the last one before the workspace.
        `when`(sessions.isBusy(t.id!!)).thenAnswer { t.phaseStatus == PhaseStatus.RUNNING }

        assertThrows(IllegalStateException::class.java) { service.start(t.id!!, "core") }

        verify(reviewMonitor, never()).prepareWorkspace(anyString(), anyString())
        verifyNoSession()
    }

    @Test
    fun `the end of the session leaves running a task whose start is being prepared`() {
        val t = task()
        githubSays(pr(mergeable = false))
        val handed = captureSession()
        service.start(t.id!!, "core")
        // Retry & continue, accepted once the merge's session was over: RUNNING for the start, which holds the task's slot.
        t.startRequestedAt = Instant.now()
        `when`(sessions.isBusy(t.id!!)).thenReturn(true)

        handed.onDone!!(t.id!!, true)

        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.RUNNING)
        assertThat(taskLog.textAppendedTo(t)).contains("Merge conflicts in core: the session finished")
    }

    @Test
    fun `when the session finishes the task gets its status back and the card fresh PR Info`() {
        val t = task()
        githubSays(pr(mergeable = false))
        val handed = captureSession()
        service.start(t.id!!, "core")
        githubSays(pr(mergeable = true))

        handed.onDone!!(t.id!!, true)

        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        assertThat(t.repoTargets.single().prConflicts).isFalse()
        assertThat(taskLog.textAppendedTo(t)).contains("Merge conflicts in core: the session finished")
    }

    @Test
    fun `a failed session gives the task its status back too - never FAILED`() {
        val t = task()
        githubSays(pr(mergeable = false))
        val handed = captureSession()
        service.start(t.id!!, "core")

        handed.onDone!!(t.id!!, false)

        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        assertThat(taskLog.textAppendedTo(t)).contains("Merge conflicts in core: the session failed")
    }

    @Test
    fun `the end of the session does not undo a phase that moved on meanwhile`() {
        val t = task()
        githubSays(pr(mergeable = false))
        val handed = captureSession()
        service.start(t.id!!, "core")
        t.phase = DeliveryPhase.IMPLEMENT
        t.phaseStatus = PhaseStatus.PENDING

        handed.onDone!!(t.id!!, true)

        assertThat(t.phase).isEqualTo(DeliveryPhase.IMPLEMENT)
        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.PENDING)
    }

    @Test
    fun `an agent's pull request gets a round on the agent's queue, and no local session`() {
        val t = task()
        t.feedbackHistory.add(DeliveryFeedback(taskId = t.id!!, phase = DeliveryPhase.REVIEW, comment = "rename the report"))
        githubSays(pr(mergeable = false))
        val rounds = agentRounds()

        val outcome = service.start(t.id!!, "core")

        assertThat(outcome.started).isTrue()
        val (feedback, agent) = rounds.single()
        assertThat(feedback.source).isEqualTo(FeedbackSource.OPERATOR)
        assertThat(feedback.text).contains("merge origin/production into ACME-1-AI-x", "Send no document")
        assertThat(feedback.repos).containsExactly("core")
        assertThat(feedback.previous.map { it.text }).containsExactly("rename the report")
        assertThat(agent).isEqualTo("bot-1")
        verifyNoSession()
    }

    @Test
    fun `an agent's round that cannot be queued gives the task its status back`() {
        val t = task()
        githubSays(pr(mergeable = false))
        agentRounds()
        `when`(
            external.dispatchReviewRound(
                anyOfType(DeliveryTask::class.java),
                anyString(),
                anyString(),
                anyOfType(AgentFeedback::class.java),
                ArgumentMatchers.any(),
                ArgumentMatchers.any(),
            ),
        ).thenThrow(RuntimeException("queue unavailable"))

        val e = assertThrows(IllegalStateException::class.java) { service.start(t.id!!, "core") }

        assertThat(e.message).contains("queue unavailable")
        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
    }
}
