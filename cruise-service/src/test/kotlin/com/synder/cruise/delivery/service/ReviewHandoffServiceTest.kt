package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.JiraStep
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.github.GitHubPr
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.shared.jpa.BaseEntity
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mock
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import org.springframework.http.HttpStatus
import org.springframework.web.client.HttpClientErrorException

/** Kotlin-safe anyList(): a matcher that hands back null would NPE on a non-null parameter. */
private fun anyLogins(): List<String> = anyList<String>() ?: emptyList()

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ReviewHandoffServiceTest {
    @Mock lateinit var taskRepository: DeliveryTaskRepository

    @Mock lateinit var gitHubClient: GitHubClient

    @Mock lateinit var jiraClient: JiraClient

    @Mock lateinit var settings: DeliverySettingsResolver

    private lateinit var reviewHandoffService: ReviewHandoffService

    private val taskLog by lazy { taskLogSpy(taskRepository) }

    /** Every write the handoff makes, as transactions: one begin and commit per write. */
    private val transactions = RecordedTransactions()

    @BeforeEach
    fun setUp() {
        // A pass reads back what an earlier one wrote: the row keeps it.
        keepLogsIn(taskRepository)
        TestWorkflow.named(settings)
        `when`(settings.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)).thenReturn(true)
        `when`(settings.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("org")
        `when`(settings.getString(DeliverySettingKeys.BOT_GITHUB_LOGIN, "")).thenReturn("cruise-bot")
        // Off by default, which is the state every test here but the routing ones describes.
        `when`(settings.getString(DeliverySettingKeys.FRONTEND_PATHS, "")).thenReturn("")
        `when`(settings.getString(DeliverySettingKeys.REVIEWERS_FRONTEND, "")).thenReturn("")
        `when`(settings.getStringListMap(DeliverySettingKeys.REPO_REVIEWERS, emptyMap())).thenReturn(emptyMap())
        // The client answers with the logins it actually asked, having dropped the pull request's author.
        // Default: everyone asked. Without it an unstubbed mock hands back null and the service NPEs on it
        // before any assertion runs — the tests that care about a shorter answer override this below.
        `when`(gitHubClient.requestReviewers(anyString(), anyString(), anyInt(), anyLogins()))
            .thenAnswer { inv -> inv.getArgument<List<String>>(3) }
        reviewHandoffService =
            ReviewHandoffService(
                gitHubClient = gitHubClient,
                deliverySettingsResolver = settings,
                taskJiraStatusService = TaskJiraStatusService(jiraClient, settings),
                taskGitHubTroubleService = troubleRecorder(taskRepository, taskLog),
                // Real identity over an empty token store: a mock would swallow the block it is handed.
                taskGitHubIdentityService = noPersonalTokens(),
                // Real assigner over the mocked client, for the same reason.
                prOpenerAssignerService = PrOpenerAssignerService(gitHubClient),
                taskLog = taskLog,
                taskWriter = taskWriter(taskRepository, transactions),
            )
    }

    // ── Helpers ──────────────────────────────────────────────────────────────────

    /** A task in [phase] with one target per (repo, prUrl) pair. */
    private fun task(
        phase: DeliveryPhase = DeliveryPhase.REVIEW,
        vararg targets: Pair<String, String?>,
    ): DeliveryTask {
        val task = DeliveryTask(issueKey = "ACME-10", phase = phase)
        val f = BaseEntity::class.java.getDeclaredField("id")
        f.isAccessible = true
        f.set(task, UUID.randomUUID())
        targets.forEach { (repo, prUrl) ->
            task.repoTargets.add(
                DeliveryRepoTarget(taskId = task.id!!, repo = repo, branch = "ACME-10-AI-test", prUrl = prUrl),
            )
        }
        return task
    }

    /**
     * The task as it stands in the database, which is what the handoff's write loads: another copy of [task], with the same
     * id and pull requests and none of what the handoff is about to change.
     */
    private fun storedCopyOf(task: DeliveryTask): DeliveryTask {
        val stored = DeliveryTask(issueKey = task.issueKey, phase = task.phase, jiraStatus = task.jiraStatus)
        val f = BaseEntity::class.java.getDeclaredField("id")
        f.isAccessible = true
        f.set(stored, task.id)
        task.repoTargets.forEach {
            stored.repoTargets.add(
                DeliveryRepoTarget(
                    taskId = task.id!!,
                    repo = it.repo,
                    branch = it.branch,
                    prUrl = it.prUrl,
                    reviewersRequested = it.reviewersRequested,
                    recommendedReviewers = it.recommendedReviewers,
                ),
            )
        }
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(stored))
        return stored
    }

    private fun withMap(map: Map<String, List<String>>) {
        `when`(settings.getStringListMap(DeliverySettingKeys.REPO_REVIEWERS, emptyMap())).thenReturn(map)
    }

    // ── Reviewers ────────────────────────────────────────────────────────────────

    @Test
    fun `requests the map's reviewers for each pull request and records who was asked`() {
        withMap(mapOf("backend" to listOf("alice", "bob"), "web" to listOf("carol")))
        val task =
            task(
                targets =
                    arrayOf(
                        "backend" to "https://github.com/org/backend/pull/1",
                        "web" to "https://github.com/org/web/pull/2",
                    ),
            )

        val stored = storedCopyOf(task)

        reviewHandoffService.onReviewEntered(task)

        verify(gitHubClient).requestReviewers("org", "backend", 1, listOf("alice", "bob"))
        verify(gitHubClient).requestReviewers("org", "web", 2, listOf("carol"))
        assertEquals("alice, bob", task.repoTargets.first { it.repo == "backend" }.reviewersRequested)
        assertEquals("carol", task.repoTargets.first { it.repo == "web" }.reviewersRequested)
        // The mark is what makes a second pass a no-op, so it has to reach the database, not just the object.
        assertEquals("alice, bob", stored.repoTargets.first { it.repo == "backend" }.reviewersRequested)
        assertEquals("carol", stored.repoTargets.first { it.repo == "web" }.reviewersRequested)
    }

    /**
     * The review monitor hands over the copy it loaded before the Jira and GitHub calls; saving that copy wrote all of it
     * back, on every pass a task spends in Review. Only what the handoff changed is written, onto the task as it is then.
     */
    @Test
    fun `what the handoff changed lands on the task as it is now, and what changed meanwhile stands`() {
        withMap(mapOf("backend" to listOf("alice")))
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))
        val stored = storedCopyOf(task)
        // Meanwhile: somebody stopped the phase, and the Jira sync mirrored the issue's labels.
        stored.phaseStatus = PhaseStatus.FAILED
        stored.jiraLabels = "AI"

        reviewHandoffService.onReviewEntered(task)

        assertEquals("alice", stored.repoTargets.single().reviewersRequested)
        assertEquals("Ready for Review", stored.jiraStatus)
        assertEquals(PhaseStatus.FAILED, stored.phaseStatus)
        assertEquals("AI", stored.jiraLabels)
        verify(taskRepository, never()).save(any(DeliveryTask::class.java) ?: task)
    }

    /**
     * With no GitHub organization nobody can be asked to review: the handoff stops before Jira is moved, so Jira
     * never says a review was asked for, and the monitor's next pass tries again.
     */
    @Test
    fun `with no GitHub organization the handoff stops before Jira is moved or anybody is asked`() {
        withMap(mapOf("backend" to listOf("alice")))
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))
        `when`(settings.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("")

        assertThrows<IllegalStateException> { reviewHandoffService.onReviewEntered(task) }

        verifyNoInteractions(jiraClient, gitHubClient)
        assertThat(transactions.events).isEmpty()
        assertNull(task.repoTargets.single().reviewersRequested)
    }

    /** The monitor retries the handoff on every pass a task spends in Review; once it is done, a pass writes nothing. */
    @Test
    fun `a handoff with nothing left to do writes nothing`() {
        withMap(mapOf("backend" to listOf("alice")))
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))
        task.jiraStatus = "Ready for Review"
        task.repoTargets.single().reviewersRequested = "alice"

        reviewHandoffService.onReviewEntered(task)

        assertThat(transactions.events).isEmpty()
        verify(taskRepository, never()).findById(any(UUID::class.java) ?: task.id!!)
        verify(taskRepository, never()).save(any(DeliveryTask::class.java) ?: task)
    }

    @Test
    fun `a map key is matched past its spaces and its case`() {
        withMap(mapOf(" Backend " to listOf("alice")))
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))

        reviewHandoffService.onReviewEntered(task)

        verify(gitHubClient).requestReviewers("org", "backend", 1, listOf("alice"))
    }

    @Test
    fun `a login listed twice is asked once`() {
        // GitHub takes the whole request or none of it, and the setting is hand-typed either way.
        withMap(mapOf("backend" to listOf("alice", "@alice", "bob")))
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))

        reviewHandoffService.onReviewEntered(task)

        verify(gitHubClient).requestReviewers("org", "backend", 1, listOf("alice", "bob"))
        assertEquals("alice, bob", task.repoTargets.first().reviewersRequested)
    }

    @Test
    fun `the bot is never asked to review — it is the author whenever the owner has no token`() {
        // GitHub rejects the whole request when the pull request's own author is in it, so nobody would be asked.
        withMap(mapOf("backend" to listOf("alice", "cruise-bot")))
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))

        reviewHandoffService.onReviewEntered(task)

        verify(gitHubClient).requestReviewers("org", "backend", 1, listOf("alice"))
        assertEquals("alice", task.repoTargets.first().reviewersRequested)
    }

    @Test
    fun `the card records who was actually asked, not who was configured`() {
        // The author is subtracted inside the client, which answers with the shorter list. Recording the
        // configured list instead would claim on the card that the author was asked to review their own
        // pull request — and would mark the handoff done for a person GitHub never heard about.
        withMap(mapOf("backend" to listOf("alice", "bob")))
        `when`(gitHubClient.requestReviewers("org", "backend", 1, listOf("alice", "bob")))
            .thenReturn(listOf("alice"))
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))

        reviewHandoffService.onReviewEntered(task)

        assertEquals("alice", task.repoTargets.first().reviewersRequested)
    }

    @Test
    fun `when every configured reviewer opened the pull request, the card says nobody was asked`() {
        // The failure this replaces: GitHub 422s the whole request, so the task sat in Review waiting for an
        // approval nobody had been asked for. Silence here would be the same outcome with no explanation.
        withMap(mapOf("backend" to listOf("alice")))
        `when`(gitHubClient.requestReviewers("org", "backend", 1, listOf("alice"))).thenReturn(emptyList())
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))

        reviewHandoffService.onReviewEntered(task)

        assertTrue(taskLog.textAppendedTo(task).contains("NO REVIEWER TO ASK"))
        assertTrue(taskLog.textAppendedTo(task).contains("Add another reviewer, or approve it yourself"))
        // Left unmarked on purpose: adding a second reviewer to the setting must take effect on the next pass.
        assertNull(task.repoTargets.first().reviewersRequested)
    }

    @Test
    fun `one target's refusal does not cost the next target its review request`() {
        withMap(mapOf("backend" to listOf("alice"), "web" to listOf("carol")))
        `when`(gitHubClient.requestReviewers("org", "backend", 1, listOf("alice")))
            .thenThrow(HttpClientErrorException(HttpStatus.FORBIDDEN, "Forbidden"))
        val task =
            task(
                targets =
                    arrayOf(
                        "backend" to "https://github.com/org/backend/pull/1",
                        "web" to "https://github.com/org/web/pull/2",
                    ),
            )

        reviewHandoffService.onReviewEntered(task)

        verify(gitHubClient).requestReviewers("org", "web", 2, listOf("carol"))
        assertNull(task.repoTargets.first { it.repo == "backend" }.reviewersRequested)
        assertEquals("carol", task.repoTargets.first { it.repo == "web" }.reviewersRequested)
    }

    /**
     * The per-repository map is the only source there is. It used to fall back to a global backend list,
     * which meant a repository nobody had listed still got somebody — at the price of a setting whose
     * purpose no one could state. Now an unlisted repository gets nobody, so it has to SAY so.
     */
    @Test
    fun `a repository missing from the map gets nobody, and the card says why`() {
        withMap(mapOf("web" to listOf("carol")))
        val task = task(targets = arrayOf("accounting" to "https://github.com/org/accounting/pull/3"))

        reviewHandoffService.onReviewEntered(task)

        verify(gitHubClient, never()).requestReviewers(anyString(), anyString(), anyInt(), anyLogins())
        assertNull(task.repoTargets.first().reviewersRequested)
        assertThat(taskLog.textAppendedTo(task)).contains("NO REVIEWER TO ASK", "accounting", "Reviewers per repository")
    }

    /**
     * The note is a log line, and the log is written at once. What the pass changed on the task is stored by the
     * handoff's own save at its end; a save of its own here wrote the whole task out a second time, as it was when the
     * pass loaded it.
     */
    @Test
    fun `the missing-reviewers note writes its log line and nothing else`() {
        withMap(mapOf("web" to listOf("carol")))
        val task = task(targets = arrayOf("accounting" to "https://github.com/org/accounting/pull/3"))

        val stored = storedCopyOf(task)

        reviewHandoffService.onReviewEntered(task)

        assertThat(taskLog.textAppendedTo(task)).contains("NO REVIEWER TO ASK")
        // One write, for the Jira move this handoff made; the note itself went to the log at once.
        assertThat(transactions.events).containsExactly("begin", "commit")
        assertEquals("Ready for Review", stored.jiraStatus)
        assertNull(stored.repoTargets.single().reviewersRequested)
        verify(taskRepository, never()).save(any(DeliveryTask::class.java) ?: task)
    }

    /** Said once: the review monitor retries this handoff on every pass for as long as the task sits there. */
    @Test
    fun `the missing-reviewers note is not repeated on every pass`() {
        withMap(mapOf("web" to listOf("carol")))
        val task = task(targets = arrayOf("accounting" to "https://github.com/org/accounting/pull/3"))

        reviewHandoffService.onReviewEntered(task)
        reviewHandoffService.onReviewEntered(task)

        // One marker, not two: the second pass finds the first one's line in the task's log.
        assertThat(taskLog.appendedTo(task).filter { it.contains("NO REVIEWER TO ASK") }).hasSize(1)
    }

    // ── Routing by what the pull request changed ─────────────────────────────────

    private fun withFrontend(
        paths: String,
        reviewers: String,
    ) {
        `when`(settings.getString(DeliverySettingKeys.FRONTEND_PATHS, "")).thenReturn(paths)
        `when`(settings.getString(DeliverySettingKeys.REVIEWERS_FRONTEND, "")).thenReturn(reviewers)
    }

    private fun prChanges(vararg files: String) {
        `when`(gitHubClient.listPrFiles(anyString(), anyString(), anyInt())).thenReturn(files.toList())
    }

    @Test
    fun `a pull request confined to the frontend folder asks the frontend reviewers alone`() {
        withMap(mapOf("accounting" to listOf("alice", "bob")))
        withFrontend(paths = "frontend", reviewers = "carol")
        prChanges("accounting/frontend/src/App.tsx", "accounting/frontend/src/api.ts")
        val task = task(targets = arrayOf("accounting" to "https://github.com/org/accounting/pull/3"))

        reviewHandoffService.onReviewEntered(task)

        verify(gitHubClient).requestReviewers("org", "accounting", 3, listOf("carol"))
    }

    @Test
    fun `a pull request touching both halves asks both`() {
        withMap(mapOf("accounting" to listOf("alice")))
        withFrontend(paths = "frontend", reviewers = "carol")
        prChanges("accounting/frontend/src/App.tsx", "accounting/src/main/kotlin/X.kt")
        val task = task(targets = arrayOf("accounting" to "https://github.com/org/accounting/pull/3"))

        reviewHandoffService.onReviewEntered(task)

        verify(gitHubClient).requestReviewers("org", "accounting", 3, listOf("alice", "carol"))
    }

    @Test
    fun `a backend-only pull request never reaches the frontend reviewers`() {
        withMap(mapOf("accounting" to listOf("alice")))
        withFrontend(paths = "frontend", reviewers = "carol")
        prChanges("accounting/src/main/kotlin/X.kt")
        val task = task(targets = arrayOf("accounting" to "https://github.com/org/accounting/pull/3"))

        reviewHandoffService.onReviewEntered(task)

        verify(gitHubClient).requestReviewers("org", "accounting", 3, listOf("alice"))
    }

    /** GitHub refused the file list: narrowing the request on a guess would drop reviewers silently. */
    @Test
    fun `an unreadable file list falls back to the repository's reviewers`() {
        withMap(mapOf("accounting" to listOf("alice")))
        withFrontend(paths = "frontend", reviewers = "carol")
        `when`(gitHubClient.listPrFiles(anyString(), anyString(), anyInt()))
            .thenThrow(RuntimeException("502 Bad Gateway"))
        val task = task(targets = arrayOf("accounting" to "https://github.com/org/accounting/pull/3"))

        reviewHandoffService.onReviewEntered(task)

        verify(gitHubClient).requestReviewers("org", "accounting", 3, listOf("alice"))
    }

    /** Nothing configured: not one extra GitHub call, and the same reviewers as before the rule existed. */
    @Test
    fun `with no frontend folders configured the pull request's files are never read`() {
        withMap(mapOf("accounting" to listOf("alice")))
        val task = task(targets = arrayOf("accounting" to "https://github.com/org/accounting/pull/3"))

        reviewHandoffService.onReviewEntered(task)

        verify(gitHubClient, never()).listPrFiles(anyString(), anyString(), anyInt())
        verify(gitHubClient).requestReviewers("org", "accounting", 3, listOf("alice"))
    }

    @Test
    fun `nothing configured — no GitHub call and no mark, so a later pass can still ask`() {
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))

        reviewHandoffService.onReviewEntered(task)

        verify(gitHubClient, never()).requestReviewers(anyString(), anyString(), anyInt(), anyLogins())
        assertNull(task.repoTargets.first().reviewersRequested)
    }

    // ── Reviewers the external agent recommended ────────────────────────────────

    // ── Early reviewers ──────────────────────────────────────────────────────────

    /** The handoff as production wires it: with the early reviewers asked first. */
    private fun handoffWith(early: EarlyReviewersService): ReviewHandoffService =
        ReviewHandoffService(
            gitHubClient = gitHubClient,
            deliverySettingsResolver = settings,
            taskJiraStatusService = TaskJiraStatusService(jiraClient, settings),
            taskGitHubTroubleService = troubleRecorder(taskRepository, taskLog),
            taskGitHubIdentityService = noPersonalTokens(),
            prOpenerAssignerService = PrOpenerAssignerService(gitHubClient),
            taskLog = taskLog,
            taskWriter = taskWriter(taskRepository, transactions),
            earlyReviewersService = early,
        )

    @Test
    fun `entering Review asks the early reviewers before the configured ones`() {
        withMap(mapOf("backend" to listOf("alice")))
        val early = mock(EarlyReviewersService::class.java)
        val handoff = handoffWith(early)
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))
        storedCopyOf(task)

        handoff.onReviewEntered(task)

        val order = inOrder(early, gitHubClient)
        order.verify(early).requestFor(task, task.repoTargets.single())
        order.verify(gitHubClient).requestReviewers("org", "backend", 1, listOf("alice"))
    }

    /**
     * A token broken for the early request is broken for the configured one: two notes of their own took turns on the card,
     * a log block each, on every pass of the review monitor for as long as the token stayed broken.
     */
    @Test
    fun `a broken token is one note on the card, however many passes retry the early and the configured requests`() {
        withMap(mapOf("backend" to listOf("alice")))
        `when`(settings.getString(DeliverySettingKeys.EARLY_REVIEWERS_PHASE, "")).thenReturn("")
        `when`(settings.getInt(DeliverySettingKeys.BOT_REVIEWERS_COUNT, 2)).thenReturn(2)
        `when`(settings.getBoolean(DeliverySettingKeys.ASSIGNEE_REVIEWER_ENABLED, true)).thenReturn(true)
        `when`(settings.botLogins()).thenReturn(setOf("review-bot-two"))
        `when`(gitHubClient.requestReviewers(anyString(), anyString(), anyInt(), anyLogins()))
            .thenThrow(HttpClientErrorException(HttpStatus.FORBIDDEN, "Forbidden"))
        val early =
            EarlyReviewersService(
                gitHubClient = gitHubClient,
                deliverySettingsResolver = settings,
                taskGitHubTroubleService = troubleRecorder(taskRepository, taskLog),
                taskGitHubIdentityService = noPersonalTokens(),
                taskPeopleLoginsService = mock(TaskPeopleLoginsService::class.java),
                taskLog = taskLog,
                taskWriter = taskWriter(taskRepository, transactions),
            )
        val handoff = handoffWith(early)
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))
        storedCopyOf(task)

        repeat(3) { handoff.onReviewEntered(task) }

        assertEquals(1, taskLog.appendedTo(task).count { it.contains("--- GITHUB TOKEN PROBLEM ---") })
        assertNull(task.repoTargets.single().earlyReviewersRequested)
        assertNull(task.repoTargets.single().reviewersRequested)
    }

    @Test
    fun `a configured reviewer asked early is not asked again, and is counted as asked`() {
        withMap(mapOf("backend" to listOf("alice", "bob")))
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))
        task.repoTargets.single().earlyReviewersRequested = "Alice, review-bot-two"
        val stored = storedCopyOf(task)

        reviewHandoffService.onReviewEntered(task)

        verify(gitHubClient).requestReviewers("org", "backend", 1, listOf("bob"))
        verify(gitHubClient, never()).requestReviewers("org", "backend", 1, listOf("alice", "bob"))
        assertEquals("alice, bob", stored.repoTargets.single().reviewersRequested)
    }

    @Test
    fun `every configured reviewer asked early — nobody is asked again and nothing says nobody was`() {
        withMap(mapOf("backend" to listOf("alice")))
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))
        task.repoTargets.single().earlyReviewersRequested = "alice"
        val stored = storedCopyOf(task)

        reviewHandoffService.onReviewEntered(task)

        verify(gitHubClient, never()).requestReviewers(anyString(), anyString(), anyInt(), anyLogins())
        assertEquals("alice", stored.repoTargets.single().reviewersRequested)
        assertFalse(taskLog.textAppendedTo(task).contains("NO REVIEWER TO ASK"))
    }

    @Test
    fun `a repository missing from the map whose pull request had early reviewers says nothing about nobody`() {
        val task = task(targets = arrayOf("accounting" to "https://github.com/org/accounting/pull/3"))
        task.repoTargets.single().earlyReviewersRequested = "review-bot-two, review-bot-one"
        storedCopyOf(task)

        reviewHandoffService.onReviewEntered(task)

        assertFalse(taskLog.textAppendedTo(task).contains("NO REVIEWER TO ASK"))
    }

    @Test
    fun `a recommended reviewer asked early is not asked again`() {
        withMap(mapOf("backend" to listOf("alice")))
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))
        task.repoTargets.single().earlyReviewersRequested = "review-bot-two"
        task.repoTargets.single().recommendedReviewers = "review-bot-two, carol"
        storedCopyOf(task)

        reviewHandoffService.onReviewEntered(task)

        verify(gitHubClient).requestReviewers("org", "backend", 1, listOf("carol"))
        verify(gitHubClient, never()).requestReviewers("org", "backend", 1, listOf("review-bot-two"))
    }

    /** GitHub rejects a whole request for one login it refuses: an agent's mistake must not cost the configured ones theirs. */
    @Test
    fun `the agent's recommended reviewers are asked too, in a request of their own after the configured ones`() {
        withMap(mapOf("backend" to listOf("alice")))
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))
        task.repoTargets.first().recommendedReviewers = "bob, alice"
        val stored = storedCopyOf(task)

        reviewHandoffService.onReviewEntered(task)

        val order = inOrder(gitHubClient)
        order.verify(gitHubClient).requestReviewers("org", "backend", 1, listOf("alice"))
        order.verify(gitHubClient).requestReviewers("org", "backend", 1, listOf("bob"))
        assertEquals("alice, bob", stored.repoTargets.first().reviewersRequested)
    }

    @Test
    fun `a recommended login GitHub refuses costs nobody else their request, and is not tried again`() {
        withMap(mapOf("backend" to listOf("alice")))
        `when`(gitHubClient.requestReviewers("org", "backend", 1, listOf("ghost")))
            .thenThrow(HttpClientErrorException(HttpStatus.UNPROCESSABLE_CONTENT, "Reviewer is not a collaborator"))
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))
        task.repoTargets.first().recommendedReviewers = "ghost"
        val stored = storedCopyOf(task)

        reviewHandoffService.onReviewEntered(task)

        verify(gitHubClient).requestReviewers("org", "backend", 1, listOf("alice"))
        assertEquals("alice", stored.repoTargets.first().reviewersRequested)
        assertNull(stored.repoTargets.first().recommendedReviewers)
        val log = taskLog.textAppendedTo(task)
        assertTrue(log.contains("ghost") && log.contains("not a collaborator"), log)
    }

    @Test
    fun `with nobody configured, the recommended reviewers are asked and no note says nobody was`() {
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))
        task.repoTargets.first().recommendedReviewers = "bob"
        storedCopyOf(task)

        reviewHandoffService.onReviewEntered(task)

        verify(gitHubClient).requestReviewers("org", "backend", 1, listOf("bob"))
        assertEquals("bob", task.repoTargets.first().reviewersRequested)
        assertFalse(taskLog.textAppendedTo(task).contains("NO REVIEWER TO ASK"))
    }

    /** A repeated request resets the approval of whoever already gave one: only somebody new is asked. */
    @Test
    fun `a pull request already asked gets only the newly recommended people`() {
        withMap(mapOf("backend" to listOf("alice")))
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))
        task.repoTargets.first().reviewersRequested = "alice"
        task.repoTargets.first().recommendedReviewers = "ALICE, carol"
        val stored = storedCopyOf(task)

        reviewHandoffService.onReviewEntered(task)

        verify(gitHubClient).requestReviewers("org", "backend", 1, listOf("carol"))
        verify(gitHubClient, never()).requestReviewers("org", "backend", 1, listOf("alice"))
        assertEquals("alice, carol", stored.repoTargets.first().reviewersRequested)
    }

    /**
     * GitHub refuses a whole request for one login it will not take — a former contributor the agent found in the history,
     * with no access to the repository any more. Each recommended person is asked on their own, so nobody else loses theirs.
     */
    @Test
    fun `one recommended login GitHub refuses costs the other recommended people nothing`() {
        withMap(mapOf("backend" to listOf("alice")))
        `when`(gitHubClient.requestReviewers("org", "backend", 1, listOf("MichaelAstreiko")))
            .thenThrow(HttpClientErrorException(HttpStatus.UNPROCESSABLE_CONTENT, "Reviews may only be requested from collaborators"))
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))
        task.repoTargets.first().recommendedReviewers = "ilya-kryskevich, MichaelAstreiko"
        val stored = storedCopyOf(task)

        reviewHandoffService.onReviewEntered(task)

        verify(gitHubClient).requestReviewers("org", "backend", 1, listOf("ilya-kryskevich"))
        assertEquals("alice, ilya-kryskevich", stored.repoTargets.first().reviewersRequested)
        assertEquals("ilya-kryskevich", stored.repoTargets.first().recommendedReviewers)
        val log = taskLog.textAppendedTo(task)
        assertTrue(log.contains("MichaelAstreiko: ") && log.contains("collaborators"), log)
        assertFalse(log.contains("ilya-kryskevich: "), log)
    }

    /** A token GitHub refuses would refuse every one of them: the rest are not tried, and wait for the next pass. */
    @Test
    fun `a credential problem stops the recommended requests and keeps them for the next pass`() {
        `when`(gitHubClient.requestReviewers("org", "backend", 1, listOf("bob")))
            .thenThrow(HttpClientErrorException(HttpStatus.FORBIDDEN, "Forbidden"))
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))
        task.repoTargets.first().reviewersRequested = "alice"
        task.repoTargets.first().recommendedReviewers = "bob, carol"
        storedCopyOf(task)

        reviewHandoffService.onReviewEntered(task)

        verify(gitHubClient, never()).requestReviewers("org", "backend", 1, listOf("carol"))
        assertEquals("bob, carol", task.repoTargets.first().recommendedReviewers)
        assertNotNull(task.githubTokenError)
    }

    /** Asked now, the recommended would mark the pull request as asked, and the configured reviewers would never be. */
    @Test
    fun `while GitHub refuses the configured request, the recommended reviewers wait for it`() {
        withMap(mapOf("backend" to listOf("typo-login")))
        `when`(gitHubClient.requestReviewers("org", "backend", 1, listOf("typo-login")))
            .thenThrow(HttpClientErrorException(HttpStatus.UNPROCESSABLE_CONTENT, "Reviewer is not a collaborator"))
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))
        task.repoTargets.first().recommendedReviewers = "bob"
        storedCopyOf(task)

        reviewHandoffService.onReviewEntered(task)

        verify(gitHubClient, never()).requestReviewers("org", "backend", 1, listOf("bob"))
        assertNull(task.repoTargets.first().reviewersRequested)
        assertEquals("bob", task.repoTargets.first().recommendedReviewers)
    }

    @Test
    fun `a recommended author of the pull request leaves the recommendation, so no later pass asks about them`() {
        withMap(mapOf("backend" to listOf("alice")))
        `when`(gitHubClient.requestReviewers("org", "backend", 1, listOf("owner"))).thenReturn(emptyList())
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))
        task.repoTargets.first().recommendedReviewers = "owner, alice"
        val stored = storedCopyOf(task)

        reviewHandoffService.onReviewEntered(task)
        reviewHandoffService.onReviewEntered(task)

        verify(gitHubClient, times(1)).requestReviewers("org", "backend", 1, listOf("owner"))
        assertEquals("alice", stored.repoTargets.first().reviewersRequested)
        assertEquals("alice", stored.repoTargets.first().recommendedReviewers)
    }

    @Test
    fun `the bot is never asked, even when the agent recommends it`() {
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))
        task.repoTargets.first().recommendedReviewers = "cruise-bot"
        storedCopyOf(task)

        reviewHandoffService.onReviewEntered(task)

        verify(gitHubClient, never()).requestReviewers(anyString(), anyString(), anyInt(), anyLogins())
    }

    @Test
    fun `a target already asked is not asked again`() {
        withMap(mapOf("backend" to listOf("alice")))
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))
        task.repoTargets.first().reviewersRequested = "alice"

        reviewHandoffService.onReviewEntered(task)

        verify(gitHubClient, never()).requestReviewers(anyString(), anyString(), anyInt(), anyLogins())
    }

    @Test
    fun `a target with no pull request is skipped`() {
        withMap(mapOf("backend" to listOf("alice")))
        val task = task(targets = arrayOf("backend" to null))

        reviewHandoffService.onReviewEntered(task)

        verify(gitHubClient, never()).requestReviewers(anyString(), anyString(), anyInt(), anyLogins())
        verify(gitHubClient, never()).getPr(anyString(), anyString(), anyInt())
        assertNull(task.repoTargets.first().reviewersRequested)
    }

    @Test
    fun `a GitHub refusal lands on the task, leaves the phase alone, and leaves the mark unset`() {
        withMap(mapOf("backend" to listOf("alice")))
        // Has to be a RestClientResponseException with a credential status: that is what
        // GitHubAuthTrouble.explain reads, and a bare RuntimeException is reported as a plain warn instead.
        `when`(gitHubClient.requestReviewers("org", "backend", 1, listOf("alice")))
            .thenThrow(HttpClientErrorException(HttpStatus.FORBIDDEN, "Forbidden"))
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))
        val statusBefore = task.phaseStatus

        reviewHandoffService.onReviewEntered(task)

        assertNotNull(task.githubTokenError)
        assertEquals(statusBefore, task.phaseStatus)
        assertNull(task.repoTargets.first().reviewersRequested)
    }

    @Test
    fun `the same credential refusal is recorded once, however many passes retry it`() {
        withMap(mapOf("backend" to listOf("alice")))
        `when`(gitHubClient.requestReviewers("org", "backend", 1, listOf("alice")))
            .thenThrow(HttpClientErrorException(HttpStatus.NOT_FOUND, "Not Found"))
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))

        // The review monitor retries the handoff on every pass; a token that will never work must not write the
        // same paragraph into the phase log every time, nor keep restamping when the problem started.
        reviewHandoffService.onReviewEntered(task)
        val firstStamp = task.githubTokenErrorAt
        reviewHandoffService.onReviewEntered(task)
        reviewHandoffService.onReviewEntered(task)

        assertEquals(1, taskLog.appendedTo(task).count { it.contains("--- GITHUB TOKEN PROBLEM ---") })
        assertEquals(firstStamp, task.githubTokenErrorAt)
    }

    @Test
    fun `a refusal that is not about credentials is put in the phase log rather than mislabelled`() {
        withMap(mapOf("backend" to listOf("ghost")))
        // 422 is the realistic one: the whole call is rejected for a login that cannot review this repo.
        `when`(gitHubClient.requestReviewers("org", "backend", 1, listOf("ghost")))
            .thenThrow(HttpClientErrorException(HttpStatus.UNPROCESSABLE_CONTENT, "Reviewer is not a collaborator"))
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))

        reviewHandoffService.onReviewEntered(task)

        // A bad reviewer login is not a token problem and must not be reported as one.
        assertNull(task.githubTokenError)
        val log = taskLog.textAppendedTo(task)
        assertTrue(
            log.contains("REVIEW REQUEST FAILED") && log.contains("backend pull request"),
            "the failure should be visible in the phase log, was: $log",
        )
        // Still unmarked, so a fixed setting is enough for the next pass to ask.
        assertNull(task.repoTargets.first().reviewersRequested)
    }

    @Test
    fun `the same refusal is written to the phase log once, however many passes retry it`() {
        withMap(mapOf("backend" to listOf("ghost")))
        `when`(gitHubClient.requestReviewers("org", "backend", 1, listOf("ghost")))
            .thenThrow(HttpClientErrorException(HttpStatus.UNPROCESSABLE_CONTENT, "Reviewer is not a collaborator"))
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))

        // The review monitor retries the handoff on every pass; a permanent refusal must not grow the log.
        reviewHandoffService.onReviewEntered(task)
        reviewHandoffService.onReviewEntered(task)
        reviewHandoffService.onReviewEntered(task)

        assertEquals(1, taskLog.appendedTo(task).count { it.contains("--- REVIEW REQUEST FAILED ---") })
    }

    // ── Assignee ─────────────────────────────────────────────────────────────────

    /** The pull request as GitHub returns it — opened by [user], assigned to [assignees]. */
    private fun pr(
        number: Int,
        user: String,
        assignees: List<String> = emptyList(),
    ) = GitHubPr(
        number = number,
        title = "t",
        state = "open",
        headRef = "ACME-10-AI-test",
        baseRef = "main",
        user = user,
        assignees = assignees,
    )

    /** All seven parameters must be matchers — Kotlin fills the defaults in as raw values otherwise. */
    private fun verifyNoAssign() = verify(gitHubClient, never()).updatePr(anyString(), anyString(), anyInt(), any(), any(), any(), anyBoolean())

    @Test
    fun `the pull request's opener becomes its assignee`() {
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))
        `when`(gitHubClient.getPr("org", "backend", 1)).thenReturn(pr(1, user = "ruslan"))

        reviewHandoffService.onReviewEntered(task)

        verify(gitHubClient).updatePr("org", "backend", 1, assignees = listOf("ruslan"))
    }

    @Test
    fun `a pull request that already has an assignee is left alone`() {
        // Also what keeps the monitor's retry pass from fighting a person who reassigned it by hand.
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))
        `when`(gitHubClient.getPr("org", "backend", 1)).thenReturn(pr(1, user = "ruslan", assignees = listOf("alice")))

        reviewHandoffService.onReviewEntered(task)

        verifyNoAssign()
    }

    @Test
    fun `an assign failure is only logged — reviewers are still asked and nothing lands on the card`() {
        withMap(mapOf("backend" to listOf("alice")))
        `when`(gitHubClient.getPr("org", "backend", 1)).thenThrow(RuntimeException("boom"))
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))

        val stored = storedCopyOf(task)

        reviewHandoffService.onReviewEntered(task)

        verify(gitHubClient).requestReviewers("org", "backend", 1, listOf("alice"))
        assertEquals("alice", stored.repoTargets.single().reviewersRequested)
        // An assignee is a convenience: its failure must not be reported as a token problem.
        assertNull(task.githubTokenError)
        assertNull(stored.githubTokenError)
    }

    // ── Jira ─────────────────────────────────────────────────────────────────────

    @Test
    fun `entering REVIEW moves the issue to the ready-for-review status`() {
        reviewHandoffService.onReviewEntered(task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1")))

        verify(jiraClient).transitionToStatus("ACME-10", "Ready for Review")
    }

    @Test
    fun `the status comes from the configured map`() {
        `when`(settings.jiraStatus(JiraStep.IMPLEMENT_DONE)).thenReturn("Code Review")

        reviewHandoffService.onReviewEntered(task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1")))

        verify(jiraClient).transitionToStatus("ACME-10", "Code Review")
    }

    @Test
    fun `an issue still at the work-start status is announced`() {
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))
        // Where the portal itself left it when the work began — the ordinary case for a task reaching Review.
        task.jiraStatus = "In Progress"

        reviewHandoffService.onReviewEntered(task)

        verify(jiraClient).transitionToStatus("ACME-10", "Ready for Review")
    }

    /**
     * The handoff announces only from where the portal left the issue. The monitor retries it on every pass, so
     * anything else is a person's decision that would otherwise be undone every ten minutes.
     */
    private fun assertJiraLeftAlone(jiraStatus: String) {
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))
        task.jiraStatus = jiraStatus

        reviewHandoffService.onReviewEntered(task)

        verify(jiraClient, never()).transitionToStatus(anyString(), anyString())
    }

    @Test
    fun `an issue already in review is not dragged back to ready-for-review`() {
        // The review monitor goes active as soon as a PR exists, so a comment on it can move the issue to
        // "In Review" while the task is still waiting for its Implement approval.
        assertJiraLeftAlone("In Review")
    }

    @Test
    fun `an issue a person already moved on to testing is not dragged back either`() {
        assertJiraLeftAlone("In Testing")
    }

    @Test
    fun `an issue already at the done status is not dragged back either`() {
        assertJiraLeftAlone("MERGE TO PROD")
    }

    @Test
    fun `an issue QA parked on the rework status is left there — it is what triggers the bug-fix flow`() {
        assertJiraLeftAlone("Rework")
    }

    @Test
    fun `an issue a person parked on a status the map has never heard of is left there too`() {
        assertJiraLeftAlone("Blocked")
    }

    /** The portal knows no status of its own: one the project did not name is one a person chose, and it stays. */
    @Test
    fun `with no work-start status named, an issue in any status is a person's decision and is left alone`() {
        TestWorkflow.named(settings, task = TestWorkflow.TASK_STATUSES - JiraStep.WORK_START)
        val task = task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1"))
        task.jiraStatus = "In Progress"

        reviewHandoffService.onReviewEntered(task)

        verify(jiraClient, never()).transitionToStatus(anyString(), anyString())
    }

    @Test
    fun `with no status named for entering Review, nothing is announced`() {
        TestWorkflow.named(settings, task = TestWorkflow.TASK_STATUSES - JiraStep.IMPLEMENT_DONE)

        reviewHandoffService.onReviewEntered(task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1")))

        verify(jiraClient, never()).transitionToStatus(anyString(), anyString())
    }

    @Test
    fun `auto-jira-transitions off — no transition at all`() {
        `when`(settings.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)).thenReturn(false)

        reviewHandoffService.onReviewEntered(task(targets = arrayOf("backend" to "https://github.com/org/backend/pull/1")))

        verify(jiraClient, never()).transitionToStatus(anyString(), anyString())
    }

    // ── Guard ────────────────────────────────────────────────────────────────────

    @Test
    fun `a task that is not in REVIEW is left completely alone`() {
        withMap(mapOf("backend" to listOf("alice")))
        val task = task(DeliveryPhase.IMPLEMENT, "backend" to "https://github.com/org/backend/pull/1")

        reviewHandoffService.onReviewEntered(task)

        verify(gitHubClient, never()).requestReviewers(anyString(), anyString(), anyInt(), anyLogins())
        verify(jiraClient, never()).transitionToStatus(anyString(), anyString())
        assertThat(transactions.events).describedAs("nothing written").isEmpty()
        verifyNoAssign()
        assertNull(task.repoTargets.first().reviewersRequested)
    }
}
