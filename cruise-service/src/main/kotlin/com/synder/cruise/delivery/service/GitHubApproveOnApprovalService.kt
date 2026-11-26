package com.synder.cruise.delivery.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.audit.domain.AuditLog
import com.synder.cruise.audit.domain.AuditOutcome
import com.synder.cruise.audit.repository.AuditLogRepository
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.integration.github.GitHubAuthTrouble
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.github.GitHubPr
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.service.UserTokenService
import com.synder.cruise.tenancy.Tenancy
import com.synder.cruise.tenancy.service.ProjectStanding
import com.synder.cruise.tenancy.service.TenantAccessService
import mu.KotlinLogging
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * Approve on GitHub at these phases (`delivery.github-approve-phases`, none by default): a developer's, lead's or project
 * manager's Approve on the card of a phase the project names (Implement, Review or a QA phase) also approves each of the
 * task's pull requests on GitHub, as them.
 *
 * Under the approver's own saved token for the task's project (My profile → GitHub tokens), never the portal's or the
 * task owner's: an approval is a person's word and GitHub shows it under the account that gave it. A phase the setting
 * does not name, or an approver who is not DEVELOPER, LEAD or PROJECT_MANAGER in the project, gets nothing posted and
 * nothing said. Only a person's Approve counts: autopilots and a QA agent's relayed approval post nothing.
 *
 * Runs last in [DeliveryService]'s after-move steps on its own `@Async` thread, so a slow GitHub cannot delay the move
 * ([com.synder.cruise.tenancy.TenantTaskDecoratorConfig] carries the project into it). Outside any transaction and
 * never failing: each pull request is asked on its own and answered in one line of the task's log. One audit row names
 * them all, FAILURE only for a real error; the approver's own pull request or one already merged or closed is expected.
 *
 * The approval carries no body, so the review monitor has nothing to answer or hand a rework session
 * ([GitHubClient.getPrReviewComments] takes only reviews with a body). It counts in
 * [com.synder.cruise.delivery.domain.ApprovalGate] like an approval from GitHub's page, and the approver becomes a past
 * reviewer of the pull request, which feeds the fallback reviewer lists of QA bug-fix PRs and QA comment reworks.
 */
@Service
class GitHubApproveOnApprovalService(
    private val settings: DeliverySettingsResolver,
    private val tenantAccessService: TenantAccessService,
    private val userTokenService: UserTokenService,
    private val gitHubClient: GitHubClient,
    private val taskLog: TaskLog,
    private val audit: AuditLogRepository,
    private val tenancy: Tenancy,
) {
    /** One pull request's answer; an [expected] refusal (own, merged or closed PR) never makes the audit row FAILURE. */
    private data class Outcome(
        val pr: String,
        val line: String,
        val approved: Boolean,
        val expected: Boolean = false,
    )

    /**
     * Approves on GitHub the pull requests of [task] that [approver] (the email of the person whose Approve moved it out
     * of [approved]) just approved. Does nothing unless the setting names [approved] and they are a developer, lead or
     * project manager of the task's project. `@Async`: returns at once.
     */
    @Async
    fun approve(
        task: DeliveryTask,
        approver: String,
        approved: DeliveryPhase,
    ) {
        if (approved.name !in settings.getList(DeliverySettingKeys.GITHUB_APPROVE_PHASES, emptyList())) return
        val standing = standingOf(approver, task) ?: return
        if (!developerOrLead(standing)) return
        val pulls = task.repoTargets.mapNotNull { target -> PrUrls.numberOf(target.prUrl)?.let { target to it } }
        if (pulls.isEmpty()) return
        val org = GitHubOrgName.of(settings)
        val token = tokenOf(approver, task)
        val enabled = enabledOrUnknown(approver)
        val ownLogin = lazy { token?.let { runCatching { gitHubClient.userForToken(it)?.login }.getOrNull() } }
        val noToken = "you have no GitHub token saved for ${standing.access.project.name} — save one in My profile → GitHub tokens"
        val outcomes = pulls.map { (target, number) -> approveOne(target, number, org, token, enabled, approver, ownLogin, noToken) }
        taskLog.append(task.id!!, outcomes.joinToString("") { "${it.line}\n" })
        record(task, approver, outcomes)
    }

    private fun standingOf(
        approver: String,
        task: DeliveryTask,
    ): ProjectStanding? =
        runCatching { task.projectId?.let { tenantAccessService.standingIn(approver, it) } }
            .onFailure { logger.warn { "${task.issueKey}: could not read the roles of $approver: ${it.message}" } }
            .getOrNull()

    /** Whether the approver holds DEVELOPER, LEAD or PROJECT_MANAGER, the roles whose word an approval on GitHub is. */
    private fun developerOrLead(standing: ProjectStanding): Boolean {
        val roles = standing.access.roles
        return Roles.DEVELOPER in roles || Roles.LEAD in roles || Roles.PROJECT_MANAGER in roles
    }

    private fun tokenOf(
        email: String,
        task: DeliveryTask,
    ): String? =
        runCatching { userTokenService.githubTokenFor(email, task.projectId) }
            .onFailure { logger.warn { "Could not read the GitHub token of $email: ${it.message}" } }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }

    /**
     * Whether [email]'s account is still enabled, read at posting time: disabling an account does not clear its saved
     * GitHub token ([com.synder.cruise.security.repository.UserRepository.disable]), which would go on posting as them.
     * A failed read answers true, since the role and token checks are where a real outage already shows.
     */
    private fun enabledOrUnknown(email: String): Boolean =
        runCatching { userTokenService.isEnabled(email) }
            .onFailure { logger.warn { "Could not read whether $email is enabled: ${it.message}" } }
            .getOrDefault(true)

    private fun approveOne(
        target: DeliveryRepoTarget,
        number: Int,
        org: String?,
        token: String?,
        enabled: Boolean,
        approver: String,
        ownLogin: Lazy<String?>,
        noToken: String,
    ): Outcome {
        val pr = "${target.repo}#$number"
        if (org == null) return notPosted(pr, GitHubOrgName.NOT_SET)
        if (!enabled) return notPosted(pr, "your account is disabled")
        if (token == null) return notPosted(pr, noToken)
        // A read, so the portal's token: whether the PR is still open is the same fact whoever asks.
        val read =
            runCatching { TaskGitHubIdentityService.asPortal { gitHubClient.getPr(org, target.repo, number) } }
                .onFailure { logger.debug { "Could not read $org/${target.repo}#$number before approving it: ${it.message}" } }
                .getOrNull()
        if (read?.merged == true) return notPosted(pr, "the pull request is already merged", expected = true)
        if (read?.state == CLOSED) return notPosted(pr, "the pull request is closed", expected = true)
        return try {
            val login = gitHubClient.approvePullRequest(token, org, target.repo, number)
            Outcome(pr, "Approved $pr on GitHub as ${login ?: approver}", approved = true)
        } catch (e: Exception) {
            logger.info { "GitHub approval of $org/${target.repo}#$number by $approver not posted: ${e.message}" }
            val (reason, expected) = reasonFor(e, "$org/${target.repo}", read, ownLogin)
            notPosted(pr, reason, expected)
        }
    }

    private fun reasonFor(
        error: Exception,
        repository: String,
        pr: GitHubPr?,
        ownLogin: Lazy<String?>,
    ): Pair<String, Boolean> {
        val status = GitHubAuthTrouble.statusOf(error)
        // GitHub refuses an approval of your own pull request; told by who opened it, not by the refusal's wording.
        // Expected: a task owner approving their own task's pull requests is routine.
        if (status == UNPROCESSABLE && pr != null && ownLogin.value?.equals(pr.user, ignoreCase = true) == true) {
            return "you opened this pull request" to true
        }
        val reason =
            when (status) {
                401 -> "GitHub did not accept your token (401) — save a new one for this project in My profile → GitHub tokens"
                403 -> "your GitHub token can't write to $repository, or isn't authorized for the organization's SSO (403)"
                404 -> "your GitHub token can't see $repository (404)"
                null -> error.message ?: error.javaClass.simpleName
                else -> "GitHub answered $status${GitHubAuthTrouble.answerOf(error)?.let { ": $it" }.orEmpty()}"
            }
        return reason to false
    }

    private fun notPosted(
        pr: String,
        reason: String,
        expected: Boolean = false,
    ) = Outcome(pr, "GitHub approval not posted for $pr: $reason", approved = false, expected = expected)

    /** One audit row for the whole batch; FAILURE only for a refusal that is not [Outcome.expected]. */
    private fun record(
        task: DeliveryTask,
        approver: String,
        outcomes: List<Outcome>,
    ) {
        val approved = outcomes.filter { it.approved }.map { it.pr }
        val failed = outcomes.filterNot { it.approved || it.expected }
        val summary =
            buildString {
                append("${task.issueKey}: approved on GitHub ")
                append(approved.joinToString().ifEmpty { "nothing" })
                if (approved.size < outcomes.size) append(" — ${outcomes.size - approved.size} not posted")
            }
        try {
            val tenant = task.projectId?.let { tenancy.tenantOf(it) }
            audit.save(
                AuditLog(
                    username = approver,
                    action = AUDIT_ACTION,
                    module = "delivery",
                    targetEntity = "delivery_task",
                    targetId = task.issueKey,
                    outcome = if (failed.isEmpty()) AuditOutcome.SUCCESS else AuditOutcome.FAILURE,
                    details = detailsOf(task, summary, outcomes),
                    orgId = tenant?.orgId,
                    projectId = task.projectId,
                ),
            )
        } catch (e: Exception) {
            logger.warn { "${task.issueKey}: the audit row of the GitHub approvals by $approver was not written: ${e.message}" }
        }
    }

    /** The audit details (summary, warnings, context) as whole JSON within the column: reasons give way first, then the PR list. */
    private fun detailsOf(
        task: DeliveryTask,
        summary: String,
        outcomes: List<Outcome>,
    ): String {
        val mapper = ObjectMapper()
        val context = mapOf("issueKey" to task.issueKey, "pullRequests" to outcomes.joinToString { it.pr })
        val full =
            mapper.writeValueAsString(
                mapOf("summary" to summary, "warnings" to outcomes.filterNot { it.approved }.map { it.line }, "context" to context),
            )
        if (full.length <= MAX_DETAILS) return full
        return mapper.writeValueAsString(mapOf("summary" to summary.take(MAX_SUMMARY), "warnings" to emptyList<String>()))
    }

    companion object {
        const val AUDIT_ACTION = "approve on github"

        /** GitHub's state of a pull request closed without a merge (a merged one says so in `merged`). */
        private const val CLOSED = "closed"

        /** GitHub's status for a review it will not take, an approval of your own pull request among them. */
        private const val UNPROCESSABLE = 422

        private const val MAX_DETAILS = 2000

        private const val MAX_SUMMARY = 1500
    }
}
