package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.BotReviewerPicker
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.shared.jpa.BaseEntity
import java.util.Optional
import java.util.UUID
import kotlin.random.Random
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mock
import org.mockito.Mockito.inOrder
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
import org.springframework.web.client.HttpServerErrorException

/** Kotlin-safe anyList(): a matcher that hands back null would NPE on a non-null parameter. */
private fun anyLogins(): List<String> = anyList<String>() ?: emptyList()

private const val PR = "https://github.com/org/core/pull/7"

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class EarlyReviewersServiceTest {
    @Mock lateinit var taskRepository: DeliveryTaskRepository

    @Mock lateinit var gitHubClient: GitHubClient

    @Mock lateinit var settings: DeliverySettingsResolver

    @Mock lateinit var taskPeopleLoginsService: TaskPeopleLoginsService

    private val taskLog by lazy { taskLogSpy(taskRepository) }

    private lateinit var earlyReviewersService: EarlyReviewersService

    private val bots = setOf("review-bot-two", "review-bot-one", "rex")

    @BeforeEach
    fun setUp() {
        `when`(settings.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("org")
        `when`(settings.getString(DeliverySettingKeys.BOT_GITHUB_LOGIN, "")).thenReturn("cruise-bot")
        `when`(settings.getString(DeliverySettingKeys.EARLY_REVIEWERS_PHASE, "")).thenReturn("")
        `when`(settings.getInt(DeliverySettingKeys.BOT_REVIEWERS_COUNT, 2)).thenReturn(2)
        `when`(settings.getBoolean(DeliverySettingKeys.ASSIGNEE_REVIEWER_ENABLED, true)).thenReturn(true)
        `when`(settings.botLogins()).thenReturn(bots)
        `when`(gitHubClient.requestReviewers(anyString(), anyString(), anyInt(), anyLogins()))
            .thenAnswer { inv -> inv.getArgument<List<String>>(3) }
        earlyReviewersService =
            EarlyReviewersService(
                gitHubClient = gitHubClient,
                deliverySettingsResolver = settings,
                taskGitHubTroubleService = troubleRecorder(taskRepository, taskLog),
                // Real identity over an empty token store: a mock would swallow the block it is handed.
                taskGitHubIdentityService = noPersonalTokens(),
                taskPeopleLoginsService = taskPeopleLoginsService,
                taskLog = taskLog,
                taskWriter = taskWriter(taskRepository),
            ).also { it.random = Random(7) }
    }

    private fun task(
        phase: DeliveryPhase = DeliveryPhase.IMPLEMENT,
        prUrl: String? = PR,
    ): DeliveryTask {
        val task = DeliveryTask(issueKey = "ACME-1", phase = phase)
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(task, UUID.randomUUID())
        task.repoTargets.add(
            DeliveryRepoTarget(taskId = task.id!!, repo = "core", branch = "ACME-1-AI", prUrl = prUrl, reviewMonitorActive = prUrl != null),
        )
        return task
    }

    /** The bots in the order [Random] seed 7 tries them, with [exclude] left out — what the service is expected to walk. */
    private fun botOrder(vararg exclude: String): List<String> = BotReviewerPicker.order(bots, exclude.toList() + "cruise-bot", Random(7))

    private fun withPeople(vararg logins: String) {
        `when`(taskPeopleLoginsService.loginsOf(any(DeliveryTask::class.java) ?: task())).thenReturn(logins.toList())
    }

    @Test
    fun `as Implement opens the pull request, the task's people are asked first, then two bots, each on their own`() {
        withPeople("alice")
        val task = task()
        val target = task.repoTargets.single()
        val (first, second) = botOrder("alice")

        earlyReviewersService.requestFor(task, target)

        val order = inOrder(gitHubClient)
        order.verify(gitHubClient).requestReviewers("org", "core", 7, listOf("alice"))
        order.verify(gitHubClient).requestReviewers("org", "core", 7, listOf(first))
        order.verify(gitHubClient).requestReviewers("org", "core", 7, listOf(second))
        verify(gitHubClient, never()).requestReviewers("org", "core", 7, listOf(botOrder("alice")[2]))
        assertThat(target.earlyReviewersRequested).isEqualTo("alice, $first, $second")
        assertThat(taskLog.textAppendedTo(task))
            .contains("EARLY REVIEWERS ASKED")
            .contains("the core pull request: alice (leading the task); $first, $second (bots, at random from Bot PR reviewers)")
    }

    /**
     * A repository can keep to its own bots: when its entry in Reviewers per repository names some of Bot PR reviewers,
     * those alone are asked early — a person named there is no bot — and the log says where they came from.
     */
    @Test
    fun `a repository whose reviewers name some of the bots gets those alone, and the log says so`() {
        `when`(settings.getStringListMap(DeliverySettingKeys.REPO_REVIEWERS, emptyMap()))
            .thenReturn(mapOf("web" to listOf("review-bot-one"), " Core " to listOf("@rex", "dana")))
        withPeople()
        val task = task()
        val target = task.repoTargets.single()

        earlyReviewersService.requestFor(task, target)

        verify(gitHubClient).requestReviewers("org", "core", 7, listOf("rex"))
        verify(gitHubClient, times(1)).requestReviewers(anyString(), anyString(), anyInt(), anyLogins())
        assertThat(target.earlyReviewersRequested).isEqualTo("rex")
        assertThat(taskLog.textAppendedTo(task))
            .contains("Asked to review the core pull request: rex (a bot, at random from core's entry in Reviewers per repository)")
    }

    @Test
    fun `a pull request already done is not asked again`() {
        val task = task()
        task.repoTargets.single().earlyReviewersRequested = "review-bot-two"

        earlyReviewersService.requestFor(task, task.repoTargets.single())

        verifyNoInteractions(gitHubClient)
    }

    @Test
    fun `set to Review, nobody is asked in Implement, and they are on entering Review`() {
        `when`(settings.getString(DeliverySettingKeys.EARLY_REVIEWERS_PHASE, "")).thenReturn("REVIEW")
        val implementing = task(DeliveryPhase.IMPLEMENT)

        earlyReviewersService.requestFor(implementing, implementing.repoTargets.single())

        verifyNoInteractions(gitHubClient)
        val reviewing = task(DeliveryPhase.REVIEW)
        earlyReviewersService.requestFor(reviewing, reviewing.repoTargets.single())
        assertThat(reviewing.repoTargets.single().earlyReviewersRequested).isNotNull()
    }

    @Test
    fun `after Review nobody is asked any more`() {
        val task = task(DeliveryPhase.PREPARATION)

        earlyReviewersService.requestFor(task, task.repoTargets.single())

        verifyNoInteractions(gitHubClient)
        assertThat(task.repoTargets.single().earlyReviewersRequested).isNull()
    }

    @Test
    fun `a bot GitHub refuses gives its place to the next one, and the log says why`() {
        val (first, second, third) = botOrder()
        `when`(gitHubClient.requestReviewers("org", "core", 7, listOf(first)))
            .thenThrow(HttpClientErrorException(HttpStatus.UNPROCESSABLE_CONTENT, "Reviews may only be requested from collaborators"))
        val task = task()

        earlyReviewersService.requestFor(task, task.repoTargets.single())

        assertThat(task.repoTargets.single().earlyReviewersRequested).isEqualTo("$second, $third")
        assertThat(taskLog.textAppendedTo(task)).contains("EARLY REVIEWERS NOT ASKED", first)
    }

    @Test
    fun `a bot that opened the pull request is not counted, and the next one is asked`() {
        val (first, second, third) = botOrder()
        `when`(gitHubClient.requestReviewers("org", "core", 7, listOf(first))).thenReturn(emptyList())
        val task = task()

        earlyReviewersService.requestFor(task, task.repoTargets.single())

        assertThat(task.repoTargets.single().earlyReviewersRequested).isEqualTo("$second, $third")
    }

    @Test
    fun `a credential problem lands on the card and leaves it undone for the next pass`() {
        `when`(gitHubClient.requestReviewers(anyString(), anyString(), anyInt(), anyLogins()))
            .thenThrow(HttpClientErrorException(HttpStatus.FORBIDDEN, "Forbidden"))
        val task = task()
        val statusBefore = task.phaseStatus

        earlyReviewersService.requestFor(task, task.repoTargets.single())
        earlyReviewersService.requestFor(task, task.repoTargets.single())

        // The configured request's own text: each one's once-only guard has to recognise the other's note.
        assertThat(task.githubTokenError).startsWith("Could not request a review on the core pull request.").contains("403")
        assertThat(task.phaseStatus).isEqualTo(statusBefore)
        assertThat(task.repoTargets.single().earlyReviewersRequested).isNull()
        assertThat(taskLog.appendedTo(task).count { it.contains("GITHUB TOKEN PROBLEM") }).isEqualTo(1)
    }

    @Test
    fun `GitHub not answering leaves it undone without a word on the card`() {
        `when`(gitHubClient.requestReviewers(anyString(), anyString(), anyInt(), anyLogins()))
            .thenThrow(HttpServerErrorException(HttpStatus.BAD_GATEWAY, "Bad Gateway"))
        val task = task()

        earlyReviewersService.requestFor(task, task.repoTargets.single())

        assertThat(task.repoTargets.single().earlyReviewersRequested).isNull()
        assertThat(task.githubTokenError).isNull()
    }

    @Test
    fun `with no bots and nobody of the task's on GitHub nothing is asked and it stays undone`() {
        `when`(settings.botLogins()).thenReturn(emptySet())
        val task = task()

        earlyReviewersService.requestFor(task, task.repoTargets.single())

        verifyNoInteractions(gitHubClient)
        assertThat(task.repoTargets.single().earlyReviewersRequested).isNull()
        assertThat(taskLog.textAppendedTo(task)).isEmpty()
    }

    @Test
    fun `a count of 0 asks the people alone, and the switch off asks the bots alone`() {
        withPeople("alice")
        `when`(settings.getInt(DeliverySettingKeys.BOT_REVIEWERS_COUNT, 2)).thenReturn(0)
        val onlyPeople = task()

        earlyReviewersService.requestFor(onlyPeople, onlyPeople.repoTargets.single())

        assertThat(onlyPeople.repoTargets.single().earlyReviewersRequested).isEqualTo("alice")
        `when`(settings.getInt(DeliverySettingKeys.BOT_REVIEWERS_COUNT, 2)).thenReturn(2)
        `when`(settings.getBoolean(DeliverySettingKeys.ASSIGNEE_REVIEWER_ENABLED, true)).thenReturn(false)
        val onlyBots = task()
        earlyReviewersService.requestFor(onlyBots, onlyBots.repoTargets.single())
        assertThat(EarlyReviewersService.logins(onlyBots.repoTargets.single().earlyReviewersRequested)).hasSize(2).doesNotContain("alice")
    }

    @Test
    fun `nobody the configured request reached is asked again, nor the portal's own account`() {
        `when`(settings.botLogins()).thenReturn(setOf("review-bot-two", "cruise-bot"))
        withPeople("alice")
        val task = task(DeliveryPhase.REVIEW)
        task.repoTargets.single().reviewersRequested = "alice, review-bot-two"

        earlyReviewersService.requestFor(task, task.repoTargets.single())

        verifyNoInteractions(gitHubClient)
    }

    @Test
    fun `the monitor's catch-up writes the mark onto the task as it is now`() {
        val task = task()
        val stored = DeliveryTask(issueKey = task.issueKey, phase = task.phase)
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(stored, task.id)
        stored.repoTargets.add(DeliveryRepoTarget(taskId = task.id!!, repo = "core", branch = "ACME-1-AI", prUrl = PR))
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(stored))

        earlyReviewersService.catchUp(task)

        assertThat(EarlyReviewersService.logins(stored.repoTargets.single().earlyReviewersRequested)).hasSize(2)
    }

    @Test
    fun `the catch-up leaves a target the monitor does not watch alone`() {
        val task = task()
        task.repoTargets.single().reviewMonitorActive = false

        earlyReviewersService.catchUp(task)

        verifyNoInteractions(gitHubClient)
    }
}
