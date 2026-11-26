package com.synder.cruise.delivery.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.delivery.config.PrimaryRepo
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.dto.PullRequestMergeOutcome
import com.synder.cruise.delivery.dto.PullRequestMergeResult
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.github.GitHubAuthTrouble
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.github.MergeMethod
import com.synder.cruise.security.Caller
import com.synder.cruise.security.service.UserTokenService
import com.synder.cruise.shared.exception.NotFoundException
import java.time.Instant
import java.util.UUID
import mu.KotlinLogging
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * Merge and Merge all on the task's Pull requests card: the project's Lead merges approved pull requests from Cruise, under
 * their own GitHub token for the project, with the project's merge method — and, when the project says so, the branch goes
 * afterwards. Who and when are [PullRequestMergeRules]; GitHub has the final word, and its refusal is said in its own words.
 *
 * Nothing moves the task: it stays in its phase, and the pull request's PR Info says Merged, as the review monitor writes a
 * merged one (its watch of it ends). Each merge is a line in the task's Log.
 */
@Service
class PullRequestMergeService(
    private val taskRepository: DeliveryTaskRepository,
    private val taskWriter: DeliveryTaskWriter,
    private val settings: DeliverySettingsResolver,
    private val gitHubClient: GitHubClient,
    private val userTokenService: UserTokenService,
    private val repoTargetTeardownService: RepoTargetTeardownService,
    private val taskLog: TaskLog,
) {
    /** What every merge of one request goes by: the task as asked, the Lead and their token, the project's choices. */
    private class Merging(
        val task: DeliveryTask,
        val email: String,
        val token: String,
        val org: String,
        val method: MergeMethod,
        val deletesBranch: Boolean,
        val threshold: Int,
        val bots: Set<String>,
    )

    /** Merges [repo]'s pull request of task [taskId]; a refusal — the caller's, the task's, the pull request's or GitHub's — is thrown with its reason. */
    fun mergeOne(
        taskId: UUID,
        repo: String,
    ): PullRequestMergeResult {
        val merging = prepare(taskId)
        val task = merging.task
        val target = requireNotNull(task.repoTargets.find { it.repo == repo }) { "$repo is not a repository of ${task.issueKey}" }
        PullRequestMergeRules.prRefusal(target, merging.threshold, merging.bots)?.let {
            throw TaskActionRefusal.conflict(TaskActionRefusal.PR_NOT_READY, it)
        }
        val result = merge(merging, target)
        AuditNote.set("${task.issueKey}: ${summary(result)}")
        if (result.outcome == PullRequestMergeOutcome.FAILED) {
            throw TaskActionRefusal.conflict(TaskActionRefusal.GITHUB_REFUSED, result.reason ?: "GitHub refused the merge")
        }
        return result
    }

    /** Merges every ready pull request of task [taskId], one after another; the others are left, each with its reason. */
    fun mergeAll(taskId: UUID): List<PullRequestMergeResult> {
        val merging = prepare(taskId)
        val task = merging.task
        val results =
            task.targetsSorted(PrimaryRepo.of(settings).orEmpty()).map { target ->
                val refusal = PullRequestMergeRules.prRefusal(target, merging.threshold, merging.bots)
                if (refusal == null) merge(merging, target) else result(target, PullRequestMergeOutcome.SKIPPED, refusal)
            }
        AuditNote.set("${task.issueKey}: ${results.joinToString("; ") { summary(it) }}")
        return results
    }

    /** The checks that hold for every pull request of the task: who asks, the project's setting, the phase, the caller's token. */
    private fun prepare(taskId: UUID): Merging {
        val task = taskRepository.findById(taskId).orElseThrow { NotFoundException("Delivery task not found: $taskId") }
        val email = Caller.email()
        if (email == null || !PullRequestMergeRules.callerIsLead()) {
            throw TaskActionRefusal.forbidden(TaskActionRefusal.NOT_LEAD, "Merging pull requests from Cruise is for the project's Lead")
        }
        if (!PullRequestMergeSettings.enabled(settings)) {
            throw TaskActionRefusal.conflict(
                TaskActionRefusal.MERGE_OFF,
                "This project does not merge pull requests from Cruise: turn on Merge pull requests from Cruise in Project settings → PR & Review",
            )
        }
        val threshold = settings.getInt(DeliverySettingKeys.APPROVAL_THRESHOLD, 2)
        val bots = settings.botLogins()
        PullRequestMergeRules.windowRefusal(task, threshold, bots)?.let {
            throw TaskActionRefusal.conflict(TaskActionRefusal.NOT_MERGEABLE_NOW, it)
        }
        val token =
            runCatching { userTokenService.githubTokenFor(email, task.projectId) }
                .onFailure { logger.warn { "Could not read the GitHub token of $email: ${it.message}" } }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: throw TaskActionRefusal.conflict(
                    TaskActionRefusal.NO_GITHUB_TOKEN,
                    "Save your GitHub token for this project on My profile: a merge from Cruise runs under your own token",
                )
        return Merging(
            task = task,
            email = email,
            token = token,
            org = GitHubOrgName.require(settings),
            method = PullRequestMergeSettings.method(settings),
            deletesBranch = PullRequestMergeSettings.deletesBranch(settings),
            threshold = threshold,
            bots = bots,
        )
    }

    /** Merges [target]'s pull request on GitHub, then deletes its branch when the project says so; GitHub's refusal is a FAILED result. */
    private fun merge(
        merging: Merging,
        target: DeliveryRepoTarget,
    ): PullRequestMergeResult {
        val taskId = merging.task.id!!
        val number = PrUrls.numberOf(target.prUrl) ?: return result(target, PullRequestMergeOutcome.SKIPPED, "${target.repo} has no pull request")
        val pr = PullRequestMergeRules.label(target)
        val how = PullRequestMergeRules.methodName(merging.method)
        try {
            asCaller(merging) { gitHubClient.mergeOrRefuse(merging.org, target.repo, number, merging.method) }
        } catch (e: Exception) {
            val why = refusalOf(e, merging, target.repo)
            logger.info { "${merging.task.issueKey}: GitHub refused to merge $pr for ${merging.email}: ${e.message}" }
            taskLog.append(taskId, "\n--- GitHub refused to merge $pr ($how) for ${merging.email}: $why ---\n")
            return result(target, PullRequestMergeOutcome.FAILED, "GitHub refused to merge $pr: $why")
        }
        markMerged(taskId, target.repo)
        val branch =
            if (merging.deletesBranch) {
                val warnings = asCaller(merging) { repoTargetTeardownService.teardownRemote(target.repo, target.branch, prUrl = null) }
                warnings.joinToString("; ").ifEmpty { "branch ${target.branch} deleted" }
            } else {
                null
            }
        taskLog.append(taskId, "\n--- Merged $pr ($how) by ${merging.email}${branch?.let { " — $it" }.orEmpty()} ---\n")
        logger.info { "${merging.task.issueKey}: merged $pr ($how) by ${merging.email}" }
        return result(target, PullRequestMergeOutcome.MERGED, branch)
    }

    /**
     * The pull request's PR Info as a merged one reads ([PrStatusReader] gives a merged pull request its state alone), written
     * onto the task as it is now; the review monitor's watch of it ends, as it does when the monitor finds one merged.
     */
    private fun markMerged(
        taskId: UUID,
        repo: String,
    ) {
        taskWriter.update(taskId) { fresh ->
            fresh.repoTargets.find { it.repo == repo }?.let { target ->
                PrStatus(state = PrState.MERGED, conflicts = null, unresolvedThreads = null, ciState = null).applyTo(target)
                target.lastReviewCheck = Instant.now()
                target.reviewMonitorActive = false
            }
        }
    }

    /** [block] under the Lead's own GitHub token for the project: GitHub records the merge, and a branch deleted after it, as theirs. */
    private fun <T> asCaller(
        merging: Merging,
        block: () -> T,
    ): T =
        CredentialResolver.withCredentials(
            mapOf(IntegrationKeys.GITHUB_TOKEN to merging.token, TaskGitHubIdentityService.GITHUB_TOKEN_OWNER to merging.email),
            block,
        )

    /** GitHub's reason for refusing the merge, in words a person acts on. */
    private fun refusalOf(
        error: Exception,
        merging: Merging,
        repo: String,
    ): String {
        val said = GitHubAuthTrouble.answerOf(error)
        val repository = "${merging.org}/$repo"
        return when (val status = GitHubAuthTrouble.statusOf(error)) {
            null -> error.message ?: error.javaClass.simpleName
            401 -> "GitHub did not accept your token (401) — save a new one for this project on My profile"
            403 -> "your GitHub token may not merge in $repository (403)${said?.let { ": $it" }.orEmpty()}"
            404 -> "your GitHub token cannot see $repository (404)"
            405 -> said ?: "GitHub will not merge it now (405)"
            409 -> "its branch moved since the last check — press Refresh and try again${said?.let { " ($it)" }.orEmpty()}"
            else -> "GitHub answered $status${said?.let { ": $it" }.orEmpty()}"
        }
    }

    private fun result(
        target: DeliveryRepoTarget,
        outcome: PullRequestMergeOutcome,
        reason: String?,
    ) = PullRequestMergeResult(repo = target.repo, pullRequest = PullRequestMergeRules.label(target), outcome = outcome, reason = reason)

    /** One result as the audit row reads it. */
    private fun summary(result: PullRequestMergeResult): String =
        when (result.outcome) {
            PullRequestMergeOutcome.MERGED -> "merged ${result.pullRequest}"
            PullRequestMergeOutcome.SKIPPED -> "skipped ${result.pullRequest} — ${result.reason}"
            PullRequestMergeOutcome.FAILED -> "could not merge ${result.pullRequest} — ${result.reason}"
        }
}
