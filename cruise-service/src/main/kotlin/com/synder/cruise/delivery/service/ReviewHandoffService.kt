package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.delivery.config.JiraStep
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.RecommendedReviewers
import com.synder.cruise.delivery.domain.ReviewerRouting
import com.synder.cruise.integration.github.GitHubAuthTrouble
import com.synder.cruise.integration.github.GitHubClient
import mu.KotlinLogging
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * What happens when a task enters the REVIEW phase: the people who review it are asked, and the Jira issue
 * says the work is ready.
 *
 * Both used to happen at the END of IMPLEMENT, which asked for a review of a pull request the portal had not
 * accepted yet — the phase does not move until somebody approves it, so reviewers were pulled in while the
 * task still sat in Implement and the ticket already claimed readiness. Entering REVIEW is the honest moment
 * for both, and it is one moment, so it is one object.
 *
 * Idempotent by design, which is what makes a GitHub refusal, a restart, or a rework path that sets the phase
 * directly recoverable without a second mechanism rather than a lost review request. Two callers rely on that:
 * [DeliveryService.advancePhase] on the way into REVIEW, and [PrReviewMonitorService]'s catch-up pass on every
 * tick a task spends there — the second is what turns "did not manage it this time" into "asked on the next
 * pass", and the only thing that covers a phase set directly, without passing the first.
 */
@Service
class ReviewHandoffService(
    private val gitHubClient: GitHubClient,
    private val deliverySettingsResolver: DeliverySettingsResolver,
    private val taskJiraStatusService: TaskJiraStatusService,
    private val taskGitHubTroubleService: TaskGitHubTroubleService,
    private val taskGitHubIdentityService: TaskGitHubIdentityService,
    private val prOpenerAssignerService: PrOpenerAssignerService,
    private val taskLog: TaskLog,
    private val taskWriter: DeliveryTaskWriter,
    /** Asked first on the way in, when the early reviewers are due on entering Review. Null only in tests that build this by hand. */
    private val earlyReviewersService: EarlyReviewersService? = null,
) {
    /**
     * Safe to call whenever a task might have entered REVIEW; does nothing for any other phase.
     *
     * Writes what it changed itself — unlike its [TaskJiraStatusService] and [TaskGitHubTroubleService] collaborators, which
     * mutate and leave the write to the caller. The mark that makes this idempotent is only worth anything once it
     * is stored, and both callers have write points of their own that this must not depend on.
     *
     * Written onto the task as it is once the Jira and GitHub calls are done, and only the fields this changed
     * ([REVIEW_MONITOR_FIELDS]), never [task] itself: the review monitor hands over the copy it loaded before them,
     * and saving that wrote everything on it back — on every pass a task spends in Review. Written even when a call
     * threw half-way: what did happen — a Jira move, a request a reviewer already has — is still true.
     */
    fun onReviewEntered(task: DeliveryTask) {
        if (task.phase != DeliveryPhase.REVIEW) return
        // Before the Jira move: with no GitHub organization nobody can be asked to review, and Jira must not say anybody was.
        githubOrg()
        val before = REVIEW_MONITOR_FIELDS.capture(task)
        try {
            announceReadyForReview(task)
            task.repoTargets.forEach {
                // Before the configured reviewers, who leave out anybody it asked (requestConfigured). A token it has just
                // found broken is the one they would be asked with: tried again on the next pass, not again now.
                val troubleBefore = task.githubTokenError
                earlyReviewersService?.requestFor(task, it)
                if (task.githubTokenError == troubleBefore) requestReviewFor(task, it)
            }
            task.repoTargets.forEach { assignOpenerFor(task, it) }
        } finally {
            if (before.anyChangeIn(task)) taskWriter.update(task.id!!) { fresh -> before.applyChanges(task, fresh) }
        }
    }

    /**
     * Announces readiness only from where the portal itself left the issue: nothing yet, the status it sets when
     * work starts, or the ready-for-review status already.
     *
     * This is deliberately a whitelist. It began as the reverse — skip the statuses that are *past* Review — and
     * that cannot work, because [PrReviewMonitorService] retries this handoff on every pass: a list of statuses
     * to leave alone has to name every status a person might choose, and each omission becomes the portal
     * dragging a ticket out of it every ten minutes, for as long as the task sits in Review. The map's own
     * `rework` — the status QA sets to trigger the bug-fix flow — was exactly such an omission. A person moving
     * the issue anywhere the portal did not put it is a decision, and this leaves it standing.
     *
     * Both statuses are the project's own (`delivery.jira-status-map`). With none named for entering Review there is
     * nothing to announce; with none named for the start of work, only an issue with no status yet counts as left by the
     * portal.
     */
    private fun announceReadyForReview(task: DeliveryTask) {
        val readyForReview = deliverySettingsResolver.jiraStatus(JiraStep.IMPLEMENT_DONE) ?: return
        val workStarted = deliverySettingsResolver.jiraStatus(JiraStep.WORK_START)
        val current = task.jiraStatus?.trim()
        val portalLeftItThere =
            current.isNullOrEmpty() ||
                (workStarted != null && current.equals(workStarted, ignoreCase = true)) ||
                current.equals(readyForReview, ignoreCase = true)
        if (!portalLeftItThere) {
            logger.info {
                "${task.issueKey} is in '$current', which the portal did not set — leaving its Jira status alone"
            }
            return
        }
        taskJiraStatusService.moveTo(task, readyForReview)
    }

    /**
     * Asks whoever [target]'s pull request is still owed a review request from: the configured reviewers while nobody
     * has been asked, then anybody the external agent recommended ([DeliveryRepoTarget.recommendedReviewers]) who has
     * not been. Public for a review round's result, whose fresh recommendations are asked at once rather than on the
     * monitor's next pass.
     *
     * Mutates [target], and the task's token problem, and leaves the write to the caller: [onReviewEntered] stores it,
     * and so does the result's own write.
     */
    fun requestReviewFor(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
    ) {
        if (task.phase != DeliveryPhase.REVIEW) return
        val recommended = recommendedNotYetAsked(target)
        if (target.reviewersRequested != null && recommended.isEmpty()) return
        val prNumber = PrUrls.numberOf(target.prUrl)
        if (prNumber == null) {
            // A target with no pull request yet is the ordinary case and says nothing. A target WITH a URL
            // that is not a pull request is a real problem that would otherwise vanish here, so it is said
            // out loud — as PrReviewMonitorService already does for the same target.
            if (target.prUrl != null) {
                logger.warn { "${task.issueKey}/${target.repo}: ${target.prUrl} is not a pull-request URL — nobody asked to review." }
            }
            return
        }
        // The configured reviewers first, and the recommended ones in a request of their own after them: GitHub rejects
        // a whole request for one login it refuses, and an agent's mistake must not cost the configured reviewers theirs.
        // A configured request GitHub refused is tried again on the next pass, and the recommended wait for it: asked
        // now, they would mark the pull request as asked, and the configured reviewers would never be.
        if (target.reviewersRequested == null && !requestConfigured(task, target, prNumber, recommended.isNotEmpty())) return
        requestRecommended(task, target, prNumber)
    }

    /**
     * Asks the reviewers the settings name for [target], answering whether that is settled — asked, or nobody there is
     * to ask — or must be tried again on the next pass. With [othersWaiting], the agent's recommended reviewers are
     * asked right after, so "nobody was asked" is not said.
     */
    private fun requestConfigured(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        prNumber: Int,
        othersWaiting: Boolean,
    ): Boolean {
        // Asked early already ([EarlyReviewersService]): counted as asked, not asked again — that would only put the pull request
        // back in their queue. With anybody asked early the task is not waiting for a review nobody was asked for.
        val askedEarly = EarlyReviewersService.logins(target.earlyReviewersRequested)
        val (alreadyAsked, logins) =
            reviewersToAskFor(task, target, prNumber).partition { login -> askedEarly.any { it.equals(login, ignoreCase = true) } }
        if (logins.isEmpty() && alreadyAsked.isNotEmpty()) {
            target.reviewersRequested = alreadyAsked.joinToString(", ")
            return true
        }
        if (logins.isEmpty()) {
            // Said on the card, not only in the log. While a global fallback list existed this was a rare
            // "both settings empty" case worth no more than a debug line; now it is the ordinary consequence
            // of a repository missing from the map, and the task would otherwise sit in Review waiting for an
            // approval nobody was ever asked for. Still not an error: filling the map is enough for the
            // monitor's next pass to ask, and reviewersRequested stays unset so it will — unless the agent's
            // recommended reviewers are asked instead.
            if (!othersWaiting && askedEarly.isEmpty()) {
                val detail =
                    "Nobody was asked to review the ${target.repo} pull request: no reviewers are configured " +
                        "for it. Add ${target.repo} to \"Reviewers per repository\" in Settings, or approve it " +
                        "yourself."
                // The line is written at once; what this pass changed on the task is stored by onReviewEntered's own write.
                if (task.logOutput?.contains(detail) != true) {
                    taskLog.append(task, "\n--- NO REVIEWER TO ASK ---\n$detail\n---\n")
                }
                logger.warn { "${task.issueKey}: $detail" }
            }
            return true
        }
        val asked =
            askOnGitHub(task, target, prNumber, logins) { reason ->
                // Not a credential problem — most often a 422 for a login that cannot review this repo (a
                // misspelling, a non-collaborator, or the pull request's own author, which is now the task
                // owner). Nothing else asks for reviewers any more, so a silent warn would mean nobody is
                // ever asked and nobody notices. NOT recorded as a token problem: it is not one.
                val detail = "Could not request a review on the ${target.repo} pull request: $reason"
                // Once only. The review monitor retries the handoff every pass, and a login that will never be
                // able to review would otherwise append the same block to the log for as long as the task lives.
                if (task.logOutput?.contains(detail) != true) {
                    taskLog.append(task, "\n--- REVIEW REQUEST FAILED ---\n$detail\n---\n")
                }
                logger.warn { "${task.issueKey}: $detail" }
            } ?: return false
        if (asked.isEmpty()) {
            // Everyone configured for this repository authored the pull request, so there is nobody left
            // to ask. Said on the card rather than only in the log: the task now sits in Review waiting
            // for an approval that no one has been asked for, and only a human can resolve that — by
            // reviewing it themselves or by adding another reviewer to the setting.
            // The rest were asked early: the request is done, with them.
            if (alreadyAsked.isNotEmpty()) target.reviewersRequested = alreadyAsked.joinToString(", ")
            if (!othersWaiting && askedEarly.isEmpty()) {
                val detail =
                    "Nobody was asked to review the ${target.repo} pull request: every reviewer configured " +
                        "for it ($logins) opened it. Add another reviewer, or approve it yourself."
                if (task.logOutput?.contains(detail) != true) {
                    taskLog.append(task, "\n--- NO REVIEWER TO ASK ---\n$detail\n---\n")
                }
                logger.warn { "${task.issueKey}: $detail" }
            }
            return true
        }
        // What was asked, not what was configured: the author is dropped inside the client, and a card
        // claiming somebody was asked when they were not is how this went unnoticed in the first place.
        target.reviewersRequested = (alreadyAsked + asked).joinToString(", ")
        logger.info { "Requested review from $asked for ${task.issueKey}/${target.repo}" }
        return true
    }

    /**
     * Asks the people the agent recommended for [target] who have not been asked yet, and adds them to
     * [DeliveryRepoTarget.reviewersRequested]: asked again, somebody would find the pull request back in their queue, on
     * every pass and for nothing.
     *
     * Each one in a request of their own. GitHub refuses a whole request for one login it will not take — and an agent
     * reading the history recommends former contributors with no access to the repository any more — so in one request
     * a single such name cost every other recommended person theirs. Whoever GitHub will not take — a login it refuses,
     * the pull request's own author — leaves the recommendation, so no pass asks for them again. A credential problem
     * would refuse every one of them: the rest are not tried, and the recommendation waits for the next pass.
     */
    private fun requestRecommended(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        prNumber: Int,
    ) {
        val logins = recommendedNotYetAsked(target)
        if (logins.isEmpty()) return
        val asked = mutableListOf<String>()
        val leaving = mutableListOf<String>()
        val refusals = mutableListOf<String>()
        for (login in logins) {
            var refusal: String? = null
            val answer = askOnGitHub(task, target, prNumber, listOf(login)) { reason -> refusal = reason }
            when {
                answer != null -> if (answer.isEmpty()) leaving += login else asked += answer
                refusal != null -> {
                    leaving += login
                    refusals += "$login: $refusal"
                }
                else -> break
            }
        }
        if (refusals.isNotEmpty()) {
            taskLog.append(
                task,
                "\n--- RECOMMENDED REVIEWERS NOT ASKED ---\nGitHub would not ask these people, recommended by the agent, to " +
                    "review the ${target.repo} pull request:\n${refusals.joinToString("\n")}\n---\n",
            )
            logger.warn { "${task.issueKey}/${target.repo}: recommended reviewers not asked — ${refusals.joinToString("; ")}" }
        }
        dropRecommended(target, leaving)
        if (asked.isEmpty()) return
        target.reviewersRequested = listOfNotNull(target.reviewersRequested, asked.joinToString(", ")).joinToString(", ")
        logger.info { "Requested review from $asked, recommended by the agent, for ${task.issueKey}/${target.repo}" }
    }

    /**
     * Asks [logins] to review [prNumber], answering who was asked (the client drops the pull request's author), or null
     * when GitHub refused. A credential problem goes on the card; any other refusal is [onRefused]'s to report.
     */
    private fun askOnGitHub(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        prNumber: Int,
        logins: List<String>,
        onRefused: (reason: String) -> Unit,
    ): List<String>? {
        val org = githubOrg()
        return try {
            // A review request carries a name on GitHub, so it is a write: the task owner's token, not the
            // portal's. Wrapped here rather than at the caller — the handoff must not depend on who called it.
            taskGitHubIdentityService.onBehalfOfOwner(task) {
                gitHubClient.requestReviewers(org, target.repo, prNumber, logins)
            }
        } catch (e: Exception) {
            // Deliberately leaves reviewersRequested unset, so the monitor's next pass tries again. The phase
            // is NOT failed: it has already moved, and what failed is not the phase's own work.
            val explained = GitHubAuthTrouble.explain(e, org, target.repo, TaskGitHubIdentityService.currentTokenOwner())
            if (explained != null) {
                val detail = reviewRequestTokenProblem(target.repo, explained)
                // Once only, for the same reason as the refusals' own notes: the review monitor retries this handoff on
                // every pass, and `record` appends a block to the phase log and restamps githubTokenErrorAt each
                // time it is called — a token that will never work would otherwise write the same paragraph
                // every ten minutes for as long as the task sits in Review, and the card would keep claiming the
                // problem started just now. Compared against the card rather than the log, so a cleared card is
                // filled again on the next pass.
                if (task.githubTokenError != detail) {
                    taskGitHubTroubleService.record(task, detail, failPhase = false)
                } else {
                    logger.debug { "${task.issueKey}: still ${detail.take(80)}…" }
                }
            } else {
                // A timeout or a reset carries no message, and "… pull request: null" tells an operator nothing.
                onRefused(e.message ?: e.javaClass.simpleName)
            }
            null
        }
    }

    /**
     * The agent's recommended reviewers for [target] nobody has asked yet, early or on entering Review — never the bot,
     * which may have opened the pull request.
     */
    private fun recommendedNotYetAsked(target: DeliveryRepoTarget): List<String> {
        val asked =
            (EarlyReviewersService.logins(target.reviewersRequested) + EarlyReviewersService.logins(target.earlyReviewersRequested))
                .map { it.lowercase() }
                .toSet()
        val bot = botLogin()
        return RecommendedReviewers
            .parse(target.recommendedReviewers)
            .filterNot { it.lowercase() in asked || it.equals(bot, ignoreCase = true) }
    }

    /** Takes [logins] off [target]'s recommendation, so no later pass asks for them. */
    private fun dropRecommended(
        target: DeliveryRepoTarget,
        logins: List<String>,
    ) {
        if (logins.isEmpty()) return
        target.recommendedReviewers =
            RecommendedReviewers.format(
                RecommendedReviewers
                    .parse(target.recommendedReviewers)
                    .filterNot { kept -> logins.any { it.equals(kept, ignoreCase = true) } },
            )
    }

    /**
     * The pull request's opener becomes its assignee, so GitHub's "assigned to you" views carry the task.
     * No mark and no card entry: [PrOpenerAssignerService] skips any pull request that already has an assignee,
     * which keeps the monitor's retry pass cheap and leaves a hand-made reassignment standing. Failures are
     * only logged — an assignee is a convenience, and a broken token already surfaces via the review
     * request above, which runs under the same identity.
     */
    private fun assignOpenerFor(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
    ) {
        val prNumber = PrUrls.numberOf(target.prUrl) ?: return
        try {
            // An assignment carries a name on GitHub, so it is a write: the task owner's token.
            taskGitHubIdentityService.onBehalfOfOwner(task) {
                prOpenerAssignerService.assignOpener(githubOrg(), target.repo, prNumber)
            }
        } catch (e: Exception) {
            logger.warn { "${task.issueKey}/${target.repo}: could not assign the opener on ${target.prUrl}: ${e.message}" }
        }
    }

    /**
     * The repository's reviewers, narrowed by what this pull request actually changes: a change confined to
     * the configured frontend folders asks the frontend reviewers alone, and a change that touches them among
     * other things asks both. See [ReviewerRouting] for the rule and for what happens when it cannot be
     * applied.
     *
     * The file list is read under the portal's token, like every other read here — what a pull request
     * changes is the same fact whoever asks, and an owner's token that cannot see the repository must not
     * decide who reviews. A failure is not fatal: it means "unknown", which routes to the repository's
     * reviewers exactly as before this rule existed.
     */
    private fun reviewersToAskFor(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        prNumber: Int,
    ): List<String> {
        val repoReviewers = configuredReviewersFor(target.repo)
        val frontendPaths = frontendPaths()
        if (frontendPaths.isEmpty() || repoReviewers.isEmpty()) return repoReviewers
        val changedFiles =
            try {
                TaskGitHubIdentityService.asPortal { gitHubClient.listPrFiles(githubOrg(), target.repo, prNumber) }
            } catch (e: Exception) {
                logger.warn {
                    "${task.issueKey}/${target.repo}: could not read the pull request's files (${e.message}) — " +
                        "asking the repository's reviewers"
                }
                emptyList()
            }
        return ReviewerRouting.reviewersFor(
            repoReviewers = repoReviewers,
            frontendReviewers = frontendReviewers(),
            changedFiles = changedFiles,
            frontendPaths = frontendPaths,
        )
    }

    private fun frontendPaths(): Set<String> =
        deliverySettingsResolver
            .getString(DeliverySettingKeys.FRONTEND_PATHS, "")
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

    private fun frontendReviewers(): List<String> =
        deliverySettingsResolver
            .getString(DeliverySettingKeys.REVIEWERS_FRONTEND, "")
            .split(",")
            .map { it.trim().removePrefix("@") }
            .filter { it.isNotEmpty() }

    /**
     * The map's logins for this repository — the only source there is. Hand-typed, so `@name`, stray spaces
     * and a login listed twice are all expected, and GitHub takes the whole request or none of it, so a
     * duplicate is worth dropping rather than sending.
     *
     * Named for the *setting* it reads: `QaCommentReworkService.reviewersFor` answers a different question
     * (the pull request's own past reviewers first), and these two must not be mistaken for each other.
     */
    private fun configuredReviewersFor(repo: String): List<String> {
        val map = deliverySettingsResolver.getStringListMap(DeliverySettingKeys.REPO_REVIEWERS, emptyMap())
        // The map is the only source. There used to be a global fallback list behind it, which meant an
        // unlisted repository still got somebody asked — at the price of a second setting nobody could
        // describe. An unlisted repository now gets nobody, and the caller says so on the card.
        val raw =
            map.entries
                .firstOrNull { it.key.trim().equals(repo, ignoreCase = true) }
                ?.value
                .orEmpty()
        // The bot is never a reviewer: it is the author of the pull request whenever the task owner has no
        // personal token, and GitHub rejects the whole request — nobody gets asked — when the author is in it.
        val bot = botLogin()
        return raw
            .map { it.trim().removePrefix("@") }
            .filter { it.isNotEmpty() && !it.equals(bot, ignoreCase = true) }
            .distinct()
    }

    private fun botLogin(): String = deliverySettingsResolver.getString(DeliverySettingKeys.BOT_GITHUB_LOGIN, "").trim().removePrefix("@")

    private fun githubOrg(): String = GitHubOrgName.require(deliverySettingsResolver)
}

/**
 * The card's note for a review request [repo]'s pull request could not make on the token in force. One text for every review
 * request — early or on entering Review — so the once-only guard of each recognises the other's: two texts took turns on
 * the card, a log block each, on every pass of the review monitor.
 */
internal fun reviewRequestTokenProblem(
    repo: String,
    explained: String,
): String = "Could not request a review on the $repo pull request. $explained"
