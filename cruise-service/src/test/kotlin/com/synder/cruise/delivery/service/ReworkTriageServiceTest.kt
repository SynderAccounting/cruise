package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.JiraHandover
import com.synder.cruise.delivery.domain.JiraHandoverState
import com.synder.cruise.delivery.domain.JiraHandoverTrigger
import com.synder.cruise.delivery.domain.PhaseGroup
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.dto.TaskBugResponse
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.JiraHandoverRepository
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.github.GitHubReviewComment
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.jira.JiraComment
import com.synder.cruise.integration.jira.JiraStatusChange
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.sources.canonicalSourceSettings
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers
import org.mockito.Mock
import org.mockito.Mockito.lenient
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

/**
 * A Jira status change says a decision was taken and nothing about why. The whole point of this service
 * is what it does with that: find the reason where people leave it, or refuse to guess and say so.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ReworkTriageServiceTest {
    @Mock lateinit var taskRepository: DeliveryTaskRepository

    @Mock lateinit var handovers: JiraHandoverRepository

    @Mock lateinit var jiraClient: JiraClient

    @Mock lateinit var gitHubClient: GitHubClient

    @Mock lateinit var settings: DeliverySettingsResolver

    @Mock lateinit var deliveryService: DeliveryService

    private lateinit var reworkTriageService: ReworkTriageService

    /** The guidance each automatic start was given — recorded, since a Kotlin captor hands back null. */
    private val startedWith = mutableListOf<String>()

    private val taskLog by lazy { taskLogSpy(taskRepository) }

    /** Two hours ago: past the grace period, so a move is triaged rather than left to settle. */
    private val movedAt: Instant = Instant.now().minus(2, ChronoUnit.HOURS)

    @BeforeEach
    fun setUp() {
        `when`(settings.getBoolean(DeliverySettingKeys.REWORK_TRIAGE_ENABLED, true)).thenReturn(true)
        TestWorkflow.named(settings)
        `when`(settings.getInt(DeliverySettingKeys.REWORK_EVIDENCE_WINDOW_MINUTES, 120)).thenReturn(120)
        `when`(settings.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("org")
        `when`(deliveryService.acceptanceBugs(anyOfType(UUID::class.java))).thenReturn(emptyList())
        `when`(deliveryService.startPhaseWithContext(anyOfType(UUID::class.java), anyOfType(String::class.java)))
            .thenAnswer {
                startedWith += it.getArgument<String>(1)
                null
            }
        reworkTriageService =
            ReworkTriageService(
                taskRepository = taskRepository,
                jiraClient = jiraClient,
                gitHubClient = gitHubClient,
                deliverySettingsResolver = settings,
                taskJiraStatusService = TaskJiraStatusService(jiraClient, settings),
                reviewCommentNoiseFilterService = ReviewCommentNoiseFilterService(settings),
                deliveryService = deliveryService,
                taskLog = taskLog,
                taskWriter = taskWriter(taskRepository),
                handovers = handovers,
                sources = canonicalSourceSettings(),
            )
        `when`(settings.getList(DeliverySettingKeys.REVIEW_COMMENT_NOISE_RULES, emptyList()))
            .thenReturn(TestWorkflow.NOISE_RULES)
    }

    private fun task(
        phase: DeliveryPhase = DeliveryPhase.TESTING,
        status: String? = "Rework",
        prUrl: String? = "https://github.com/org/backend/pull/7",
        handled: Instant? = null,
    ): DeliveryTask {
        val task = DeliveryTask(issueKey = "ACME-9", phase = phase, phaseStatus = PhaseStatus.WAITING_APPROVAL)
        val f = BaseEntity::class.java.getDeclaredField("id")
        f.isAccessible = true
        f.set(task, UUID.randomUUID())
        task.jiraStatus = status
        task.reworkHandledAt = handled
        task.repoTargets.add(
            DeliveryRepoTarget(taskId = task.id!!, repo = "backend", branch = "ACME-9-AI-x", prUrl = prUrl, reviewMonitorActive = true),
        )
        `when`(taskRepository.findByPhaseIn(listOf(DeliveryPhase.REVIEW) + PhaseGroup.QA.phases)).thenReturn(listOf(task))
        // What a write loads: the same task, unless a test says it changed meanwhile.
        lenient().`when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(jiraClient.lastTransitionTo("ACME-9", "Rework"))
            .thenReturn(JiraStatusChange(to = "Rework", at = movedAt, author = "Jane QA"))
        return task
    }

    private fun jiraSays(vararg texts: String) {
        `when`(jiraClient.getComments("ACME-9", 50))
            .thenReturn(texts.map { JiraComment(author = "Jane QA", created = movedAt.plusSeconds(60), text = it) })
    }

    private fun prSays(vararg bodies: String) {
        `when`(gitHubClient.getPrReviewComments("org", "backend", 7)).thenReturn(
            bodies.mapIndexed { i, b ->
                GitHubReviewComment(
                    id = i.toLong(),
                    user = "bob",
                    body = b,
                    path = "src/Main.kt",
                    createdAt = movedAt.minusSeconds(300).toString(),
                )
            },
        )
    }

    // ── Evidence found → back to IMPLEMENT ───────────────────────────────────────

    @Test
    fun `a Jira comment around the move sends the task back to implement with it`() {
        val task = task()
        jiraSays("the totals are still wrong for refunds")

        reworkTriageService.scan()

        assertThat(task.phase).isEqualTo(DeliveryPhase.IMPLEMENT)
        assertThat(task.phaseStatus).isEqualTo(PhaseStatus.PENDING)
        val guidance = argumentOfStartPhase()
        assertThat(guidance).contains("the totals are still wrong for refunds", "Jane QA")
        assertThat(task.reworkWarning).isNull()
        assertThat(taskLog.appendedTo(task)).containsExactly("\n--- SENT BACK TO IMPLEMENT BY A JIRA REWORK ---\n$guidance\n---\n")
    }

    /** The task as somebody else left it while the pass read Jira and GitHub: the same row, another copy. */
    private fun meanwhile(
        loaded: DeliveryTask,
        phase: DeliveryPhase = loaded.phase,
    ): DeliveryTask {
        val now = DeliveryTask(issueKey = "ACME-9", phase = phase, phaseStatus = PhaseStatus.WAITING_APPROVAL)
        val f = BaseEntity::class.java.getDeclaredField("id")
        f.isAccessible = true
        f.set(now, loaded.id)
        now.jiraStatus = loaded.jiraStatus
        now.qaTester = "Nataliya"
        now.repoTargets.add(
            DeliveryRepoTarget(
                taskId = loaded.id!!,
                repo = "backend",
                branch = "ACME-9-AI-x",
                prUrl = loaded.repoTargets.first().prUrl,
                reviewMonitorActive = true,
            ),
        )
        `when`(taskRepository.findById(loaded.id!!)).thenReturn(Optional.of(now))
        return now
    }

    /** The pass loads every task before it reads Jira and GitHub for each: what it decides goes onto the task as it is. */
    @Test
    fun `the send-back is written onto the task as it is now, not onto the copy the pass loaded`() {
        val loaded = task()
        jiraSays("the totals are still wrong for refunds")
        val now = meanwhile(loaded)

        reworkTriageService.scan()

        assertThat(now.phase).isEqualTo(DeliveryPhase.IMPLEMENT)
        assertThat(now.reworkHandledAt).isEqualTo(movedAt)
        assertThat(now.repoTargets.first().reviewMonitorActive).isFalse()
        assertThat(now.qaTester).describedAs("what somebody else wrote meanwhile stands").isEqualTo("Nataliya")
        assertThat(loaded.phase).describedAs("the copy the pass loaded is not what was written").isEqualTo(DeliveryPhase.TESTING)
    }

    @Test
    fun `a task that moved on while its rework was read is left where it is`() {
        val loaded = task()
        jiraSays("the totals are still wrong for refunds")
        val now = meanwhile(loaded, phase = DeliveryPhase.DONE)

        reworkTriageService.scan()

        assertThat(now.phase).isEqualTo(DeliveryPhase.DONE)
        assertThat(startedWith).isEmpty()
        assertThat(taskLog.appendedTo(now)).isEmpty()
    }

    @Test
    fun `review comments on the pull request count as evidence too`() {
        val task = task()
        jiraSays()
        prSays("this null check is in the wrong place")

        reworkTriageService.scan()

        assertThat(task.phase).isEqualTo(DeliveryPhase.IMPLEMENT)
        assertThat(argumentOfStartPhase()).contains("this null check is in the wrong place", "PR #7")
    }

    @Test
    fun `the pull request is kept — a reviewer asking for changes did not ask to lose the review`() {
        val task = task()
        jiraSays("please rename the flag")

        reworkTriageService.scan()

        assertThat(task.repoTargets.first().prUrl).isEqualTo("https://github.com/org/backend/pull/7")
        assertThat(task.repoTargets.first().branch).isEqualTo("ACME-9-AI-x")
        // Silenced while the branch takes new commits; the lifecycle arms them again on the way to Review.
        assertThat(task.repoTargets.first().reviewMonitorActive).isFalse()
    }

    @Test
    fun `a task in Review is triaged the same way`() {
        val task = task(phase = DeliveryPhase.REVIEW)
        jiraSays("the migration is missing")

        reworkTriageService.scan()

        assertThat(task.phase).isEqualTo(DeliveryPhase.IMPLEMENT)
    }

    @Test
    fun `a Review sent back ends its QA hand-over`() {
        val task = task(phase = DeliveryPhase.REVIEW)
        val attempt =
            JiraHandover(
                taskId = task.id!!,
                phase = DeliveryPhase.REVIEW,
                trigger = JiraHandoverTrigger.AUTOPILOT,
                requestedBy = "autopilot",
            )
        `when`(handovers.lockRunning(task.id!!)).thenReturn(attempt)
        jiraSays("the migration is missing")

        reworkTriageService.scan()

        assertThat(task.phase).isEqualTo(DeliveryPhase.IMPLEMENT)
        assertThat(attempt.state).isEqualTo(JiraHandoverState.FAILED)
        assertThat(attempt.error).contains("Jira Rework")
    }

    // ── Nothing found → a warning, and nothing else ──────────────────────────────

    @Test
    fun `no explanation anywhere leaves the task alone and warns`() {
        val task = task()
        jiraSays()
        prSays()

        reworkTriageService.scan()

        assertThat(task.phase).isEqualTo(DeliveryPhase.TESTING)
        assertThat(task.reworkWarning).contains("Jane QA", "without saying why")
        assertThat(startedWith).isEmpty()
    }

    @Test
    fun `a comment far outside the window does not count as an explanation`() {
        val task = task()
        `when`(jiraClient.getComments("ACME-9", 50))
            .thenReturn(listOf(JiraComment(author = "Jane QA", created = movedAt.minus(9, ChronoUnit.HOURS), text = "old chatter")))

        reworkTriageService.scan()

        assertThat(task.phase).isEqualTo(DeliveryPhase.TESTING)
        assertThat(task.reworkWarning).isNotNull()
    }

    @Test
    fun `the warning goes away once the issue leaves Rework`() {
        val task = task(status = "In Testing")
        task.reworkWarning = "somebody moved this without saying why"

        reworkTriageService.scan()

        assertThat(task.reworkWarning).isNull()
    }

    // ── Whose job it is ──────────────────────────────────────────────────────────

    @Test
    fun `a task with acceptance bugs is left to the bug-fix flow`() {
        val task = task()
        jiraSays("see the bugs")
        `when`(deliveryService.acceptanceBugs(task.id!!))
            .thenReturn(listOf(TaskBugResponse("ACME-10", "totals wrong", "Open", "Acceptance Bug", null, null)))

        reworkTriageService.scan()

        assertThat(task.phase).isEqualTo(DeliveryPhase.TESTING)
        assertThat(task.reworkWarning).isNull()
        assertThat(startedWith).isEmpty()
    }

    @Test
    fun `a Jira read that fails is treated as somebody else's task, not as no bugs`() {
        val task = task()
        jiraSays("something is wrong")
        `when`(deliveryService.acceptanceBugs(task.id!!)).thenThrow(IllegalStateException("Jira down"))

        reworkTriageService.scan()

        assertThat(task.phase).isEqualTo(DeliveryPhase.TESTING)
    }

    // ── Only once per move ───────────────────────────────────────────────────────

    @Test
    fun `the same move is not triaged twice`() {
        val task = task(handled = movedAt)
        jiraSays("the totals are still wrong")

        reworkTriageService.scan()

        assertThat(task.phase).isEqualTo(DeliveryPhase.TESTING)
        assertThat(startedWith).isEmpty()
    }

    @Test
    fun `a fresh move is left to settle before it is triaged`() {
        // Somebody moves the ticket and writes why a minute later; triaging instantly would warn about a
        // missing explanation that is already being typed, and record that against the move for good.
        val task = task()
        `when`(jiraClient.lastTransitionTo("ACME-9", "Rework"))
            .thenReturn(JiraStatusChange(to = "Rework", at = Instant.now().minusSeconds(60), author = "Jane QA"))
        jiraSays()

        reworkTriageService.scan()

        assertThat(task.reworkWarning).isNull()
        assertThat(task.reworkHandledAt).isNull()
    }

    @Test
    fun `the whole thing can be switched off`() {
        `when`(settings.getBoolean(DeliverySettingKeys.REWORK_TRIAGE_ENABLED, true)).thenReturn(false)
        val task = task()
        jiraSays("still broken")

        reworkTriageService.scan()

        assertThat(task.phase).isEqualTo(DeliveryPhase.TESTING)
    }

    // ── Helpers ──────────────────────────────────────────────────────────────────

    /** Kotlin-safe any(): the plain matcher returns null, which a non-null parameter refuses. */
    @Suppress("UNCHECKED_CAST")
    private fun <T> anyOfType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

    private fun argumentOfStartPhase(): String = startedWith.single()
}
