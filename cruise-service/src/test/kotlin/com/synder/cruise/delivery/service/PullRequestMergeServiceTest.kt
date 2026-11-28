package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.dto.PullRequestMergeOutcome
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.GitHubApiException
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.github.MergeMethod
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.service.UserTokenService
import com.synder.cruise.shared.jpa.BaseEntity
import java.nio.charset.StandardCharsets
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.ArgumentMatchers
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.ArgumentMatchers.isNull
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.client.HttpClientErrorException

@Suppress("UNCHECKED_CAST")
private fun <T> anyOfType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

/**
 * Merge and Merge all on the Pull requests card: only the project's Lead, only from Review approved until Done, only a pull
 * request that is ready, under the Lead's own GitHub token — and the task stays where it is.
 */
class PullRequestMergeServiceTest {
    private val tasks = mock(DeliveryTaskRepository::class.java)
    private val settings = mock(DeliverySettingsResolver::class.java)
    private val gitHub = mock(GitHubClient::class.java)
    private val tokens = mock(UserTokenService::class.java)
    private val teardown = mock(RepoTargetTeardownService::class.java)
    private val taskLog = taskLogSpy(tasks)
    private val service = PullRequestMergeService(tasks, taskWriter(tasks), settings, gitHub, tokens, teardown, taskLog)

    private val lead = "lead@acme.example"

    @BeforeEach
    fun setUp() {
        `when`(settings.getBoolean(DeliverySettingKeys.PR_MERGE_ENABLED, false)).thenReturn(true)
        `when`(settings.getString(DeliverySettingKeys.PR_MERGE_METHOD, MergeMethod.SQUASH.name)).thenReturn("")
        `when`(settings.getInt(DeliverySettingKeys.APPROVAL_THRESHOLD, 2)).thenReturn(1)
        `when`(settings.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("acme-org")
        `when`(settings.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("api")
        `when`(tokens.githubTokenFor(eq(lead) ?: lead, ArgumentMatchers.any())).thenReturn("lead-token")
        signIn(lead, Roles.LEAD)
    }

    @AfterEach
    fun tearDown() = SecurityContextHolder.clearContext()

    private fun signIn(
        email: String,
        vararg roles: String,
    ) {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken(email, "x", roles.map { SimpleGrantedAuthority("ROLE_$it") })
    }

    /** ACME-7 in [phase] with one repository per [targets] entry: its name, PR number, and what the last check saw. */
    private fun task(
        phase: DeliveryPhase = DeliveryPhase.TESTING,
        vararg targets: Ready = arrayOf(Ready("api", 1255)),
    ): DeliveryTask {
        val task = DeliveryTask(issueKey = "ACME-7", summary = "s", phase = phase, phaseStatus = PhaseStatus.WAITING_APPROVAL)
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(task, UUID.randomUUID())
        targets.forEach {
            task.repoTargets.add(
                DeliveryRepoTarget(
                    taskId = task.id!!,
                    repo = it.repo,
                    branch = "ACME-7-AI-${it.repo}",
                    branchCreated = true,
                    prUrl = "https://github.com/acme-org/${it.repo}/pull/${it.number}",
                    approvalCount = it.approvals,
                    approvedBy = if (it.approvals > 0) "kate" else null,
                    prState = PrState.OPEN.name,
                    prConflicts = it.conflicts,
                    prCiState = it.ci,
                    reviewMonitorActive = true,
                ),
            )
        }
        `when`(tasks.findById(task.id!!)).thenReturn(Optional.of(task))
        return task
    }

    private data class Ready(
        val repo: String,
        val number: Int,
        val approvals: Int = 1,
        val conflicts: Boolean? = false,
        val ci: String? = "SUCCESS",
    )

    private fun refusal(block: () -> Unit): TaskActionRefusal = assertThrows<TaskActionRefusal> { block() }

    @Test
    fun `a Lead merges a ready pull request under their own token, with the project's method, and the task stays where it is`() {
        val t = task()
        var tokenInForce: String? = null
        doAnswer { tokenInForce = CredentialResolver.overrideOf(IntegrationKeys.GITHUB_TOKEN) }
            .`when`(gitHub)
            .mergeOrRefuse("acme-org", "api", 1255, MergeMethod.SQUASH, null)

        val result = service.mergeOne(t.id!!, "api")

        assertThat(result.outcome).isEqualTo(PullRequestMergeOutcome.MERGED)
        assertThat(result.pullRequest).isEqualTo("api #1255")
        assertThat(tokenInForce).isEqualTo("lead-token")
        assertThat(t.phase).isEqualTo(DeliveryPhase.TESTING)
        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        val target = t.repoTargets.single()
        assertThat(target.prState).isEqualTo(PrState.MERGED.name)
        assertThat(target.reviewMonitorActive).isFalse()
        assertThat(taskLog.textAppendedTo(t)).contains("Merged api #1255 (squash) by $lead")
        verify(teardown, never()).teardownRemote(anyString(), anyString(), isNull())
    }

    @Test
    fun `the project's merge method is used, and the branch goes when the project says so`() {
        `when`(settings.getString(DeliverySettingKeys.PR_MERGE_METHOD, MergeMethod.SQUASH.name)).thenReturn("REBASE")
        `when`(settings.getBoolean(DeliverySettingKeys.PR_MERGE_DELETE_BRANCH, false)).thenReturn(true)
        `when`(teardown.teardownRemote("api", "ACME-7-AI-api", null)).thenReturn(emptyList())
        val t = task()

        val result = service.mergeOne(t.id!!, "api")

        verify(gitHub).mergeOrRefuse("acme-org", "api", 1255, MergeMethod.REBASE, null)
        verify(teardown).teardownRemote("api", "ACME-7-AI-api", null)
        assertThat(result.reason).isEqualTo("branch ACME-7-AI-api deleted")
        assertThat(taskLog.textAppendedTo(t)).contains("Merged api #1255 (rebase) by $lead")
    }

    @Test
    fun `Review approved opens merging`() {
        val t = task(DeliveryPhase.REVIEW)

        assertThat(service.mergeOne(t.id!!, "api").outcome).isEqualTo(PullRequestMergeOutcome.MERGED)
        assertThat(t.phase).isEqualTo(DeliveryPhase.REVIEW)
    }

    @Test
    fun `a Project Manager or a manager who is not the project's Lead is refused`() {
        val t = task()
        signIn("pm@acme.example", Roles.PROJECT_MANAGER, Roles.MANAGER)

        val e = refusal { service.mergeOne(t.id!!, "api") }

        assertThat(e.status).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(e.code).isEqualTo(TaskActionRefusal.NOT_LEAD)
        verify(gitHub, never()).mergeOrRefuse(anyString(), anyString(), anyInt(), anyOfType(MergeMethod::class.java), ArgumentMatchers.any())
    }

    @Test
    fun `a Developer is refused`() {
        val t = task()
        signIn("dev@acme.example", Roles.DEVELOPER)

        assertThat(refusal { service.mergeAll(t.id!!) }.code).isEqualTo(TaskActionRefusal.NOT_LEAD)
    }

    @Test
    fun `a project that does not merge from Cruise refuses, saying where to turn it on`() {
        `when`(settings.getBoolean(DeliverySettingKeys.PR_MERGE_ENABLED, false)).thenReturn(false)
        val t = task()

        val e = refusal { service.mergeOne(t.id!!, "api") }

        assertThat(e.code).isEqualTo(TaskActionRefusal.MERGE_OFF)
        assertThat(e.message).contains("Project settings → PR & Review")
    }

    @Test
    fun `before the review is approved nothing is merged`() {
        val implementing = task(DeliveryPhase.IMPLEMENT)
        assertThat(refusal { service.mergeOne(implementing.id!!, "api") }.code).isEqualTo(TaskActionRefusal.NOT_MERGEABLE_NOW)

        val unapproved = task(DeliveryPhase.REVIEW, Ready("api", 1255, approvals = 0))
        val e = refusal { service.mergeOne(unapproved.id!!, "api") }

        assertThat(e.code).isEqualTo(TaskActionRefusal.NOT_MERGEABLE_NOW)
        assertThat(e.message).contains("not approved yet")
    }

    @Test
    fun `a done task merges nothing`() {
        val t = task(DeliveryPhase.DONE)

        val e = refusal { service.mergeOne(t.id!!, "api") }

        assertThat(e.code).isEqualTo(TaskActionRefusal.NOT_MERGEABLE_NOW)
        assertThat(e.message).contains("done")
    }

    @Test
    fun `a pull request with conflicts is refused with what to do`() {
        val t = task(DeliveryPhase.TESTING, Ready("web", 881, conflicts = true))

        val e = refusal { service.mergeOne(t.id!!, "web") }

        assertThat(e.code).isEqualTo(TaskActionRefusal.PR_NOT_READY)
        assertThat(e.message).isEqualTo("web #881 has conflicts with its base: resolve them first")
    }

    @Test
    fun `a pull request whose build is failing is refused`() {
        val t = task(DeliveryPhase.TESTING, Ready("web", 881, ci = "FAILURE"))

        val e = refusal { service.mergeOne(t.id!!, "web") }

        assertThat(e.code).isEqualTo(TaskActionRefusal.PR_NOT_READY)
        assertThat(e.message).contains("build of web #881 is failing")
    }

    @Test
    fun `a Lead with no GitHub token for the project is told to save one`() {
        `when`(tokens.githubTokenFor(eq(lead) ?: lead, ArgumentMatchers.any())).thenReturn(null)
        val t = task()

        val e = refusal { service.mergeOne(t.id!!, "api") }

        assertThat(e.code).isEqualTo(TaskActionRefusal.NO_GITHUB_TOKEN)
        assertThat(e.message).startsWith("Save your GitHub token for this project on My profile")
    }

    @Test
    fun `GitHub's refusal is said in its own words, and the pull request stays open`() {
        val t = task()
        val body = """{"message":"At least 1 approving review is required by reviewers with write access."}"""
        val refused =
            HttpClientErrorException.create(
                HttpStatus.METHOD_NOT_ALLOWED,
                "Method Not Allowed",
                HttpHeaders(),
                body.toByteArray(),
                StandardCharsets.UTF_8,
            )
        doThrow(GitHubApiException("mergePr failed (405): $body", refused))
            .`when`(gitHub)
            .mergeOrRefuse("acme-org", "api", 1255, MergeMethod.SQUASH, null)

        val e = refusal { service.mergeOne(t.id!!, "api") }

        assertThat(e.code).isEqualTo(TaskActionRefusal.GITHUB_REFUSED)
        assertThat(e.message).isEqualTo("GitHub refused to merge api #1255: At least 1 approving review is required by reviewers with write access.")
        assertThat(t.repoTargets.single().prState).isEqualTo(PrState.OPEN.name)
    }

    @Test
    fun `Merge all merges the ready ones and leaves the others with their reasons`() {
        val t =
            task(
                DeliveryPhase.TESTING,
                Ready("api", 1255),
                Ready("jobs", 412),
                Ready("web", 881, conflicts = true),
            )

        val results = service.mergeAll(t.id!!)

        assertThat(results.map { it.repo to it.outcome }).containsExactly(
            "api" to PullRequestMergeOutcome.MERGED,
            "jobs" to PullRequestMergeOutcome.MERGED,
            "web" to PullRequestMergeOutcome.SKIPPED,
        )
        assertThat(results.last().reason).isEqualTo("web #881 has conflicts with its base: resolve them first")
        verify(gitHub).mergeOrRefuse("acme-org", "api", 1255, MergeMethod.SQUASH, null)
        verify(gitHub).mergeOrRefuse("acme-org", "jobs", 412, MergeMethod.SQUASH, null)
        verify(gitHub, never()).mergeOrRefuse(anyString(), eq("web") ?: "web", anyInt(), anyOfType(MergeMethod::class.java), ArgumentMatchers.any())
        assertThat(t.phase).isEqualTo(DeliveryPhase.TESTING)
    }

    @Test
    fun `the task page offers merging to the Lead alone, with why each pull request is not ready`() {
        val t = task(DeliveryPhase.TESTING, Ready("api", 1255), Ready("web", 881, conflicts = true))

        val offer = PullRequestMergeRules.offer(t, settings, emptySet())

        assertThat(offer?.method).isEqualTo(MergeMethod.SQUASH)
        assertThat(offer?.refusals).isEqualTo(mapOf("web" to "web #881 has conflicts with its base: resolve them first"))

        signIn("dev@acme.example", Roles.DEVELOPER)
        assertThat(PullRequestMergeRules.offer(t, settings, emptySet())).isNull()
    }

    @Test
    fun `the merge method is checked as it is saved`() {
        val validator = PullRequestMergeSettings()

        assertThat(validator.validate(DeliverySettingKeys.PR_MERGE_METHOD, " rebase ")).isEqualTo("REBASE")
        assertThat(validator.validate(DeliverySettingKeys.PR_MERGE_METHOD, "")).isEqualTo("")
        assertThrows<IllegalArgumentException> { validator.validate(DeliverySettingKeys.PR_MERGE_METHOD, "FAST_FORWARD") }
        assertThat(validator.validate(DeliverySettingKeys.BASE_BRANCH, "anything")).isEqualTo("anything")
    }
}
