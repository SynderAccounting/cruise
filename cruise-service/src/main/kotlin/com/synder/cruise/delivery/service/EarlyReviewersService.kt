package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.delivery.domain.BotReviewerPicker
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.integration.github.GitHubAuthTrouble
import com.synder.cruise.integration.github.GitHubClient
import kotlin.random.Random
import mu.KotlinLogging
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/** What [EarlyReviewersService.catchUp] owns on a task: the mark, and the card's token problem a refused request records. */
private val EARLY_REVIEWERS_FIELDS =
    OwnedFields(
        taskFields = listOf(DeliveryTask::githubTokenError, DeliveryTask::githubTokenErrorAt),
        targetFields = listOf(DeliveryRepoTarget::earlyReviewersRequested),
        targetKey = { it.repo to it.prUrl },
    )

/**
 * The reviewers a task's pull request gets before the configured ones: the people who lead the task ([TaskPeopleLoginsService])
 * and a few review bots, picked at random ([BotReviewerPicker]) — the repository's own when its entry in Reviewers per
 * repository names some of Bot PR reviewers, else any of them ([botPool]). Asked once per pull request, at the
 * moment `delivery.early-reviewers-phase` names — by default as soon as Implement opens it, so the bots' comments are in
 * and answered by the time a person looks — and on every pass of the review monitor after that while it has not been
 * done, which is what turns a GitHub refusal, a restart or a setting changed later into "asked on the next pass".
 *
 * Never after REVIEW: past it the pull request has been approved by people, and a review request there is only noise.
 */
@Service
class EarlyReviewersService(
    private val gitHubClient: GitHubClient,
    private val deliverySettingsResolver: DeliverySettingsResolver,
    private val taskGitHubTroubleService: TaskGitHubTroubleService,
    private val taskGitHubIdentityService: TaskGitHubIdentityService,
    private val taskPeopleLoginsService: TaskPeopleLoginsService,
    private val taskLog: TaskLog,
    private val taskWriter: DeliveryTaskWriter,
) {
    /** The order the bots are tried in; a seeded one in tests. */
    internal var random: Random = Random.Default

    /** Whether [task] is where its pull requests get their early reviewers: from the configured phase through REVIEW. */
    fun inWindow(task: DeliveryTask): Boolean = task.phase in firstPhase()..DeliveryPhase.REVIEW

    /**
     * Asks [target]'s pull request's early reviewers, unless that is done, or [task] is outside [inWindow]. Mutates [target]
     * (the mark) and the task's token problem, and leaves the write to the caller, whose own write already carries both.
     */
    fun requestFor(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
    ) {
        if (target.earlyReviewersRequested != null || !inWindow(task)) return
        val prNumber = PrUrls.numberOf(target.prUrl) ?: return
        // Somebody the configured request already reached — the phase was switched to REVIEW, or a count raised from 0 —
        // is not asked again: it would only put the pull request back in their queue.
        val alreadyAsked = logins(target.reviewersRequested)
        val people =
            if (deliverySettingsResolver.getBoolean(DeliverySettingKeys.ASSIGNEE_REVIEWER_ENABLED, true)) {
                taskPeopleLoginsService.loginsOf(task).filterNot { login -> alreadyAsked.any { it.equals(login, ignoreCase = true) } }
            } else {
                emptyList()
            }
        val count = deliverySettingsResolver.getInt(DeliverySettingKeys.BOT_REVIEWERS_COUNT, DEFAULT_BOT_COUNT).coerceAtLeast(0)
        val pool = botPool(target.repo)
        val bots =
            if (count == 0) {
                emptyList()
            } else {
                BotReviewerPicker.order(pool.bots, alreadyAsked + people + portalLogin(), random)
            }
        // Nobody to ask — no bots configured, nobody of the task's on GitHub: left undone, so a setting filled in later
        // still reaches this pull request on the monitor's next pass. Said nowhere: it is the ordinary state of a project
        // without review bots.
        if (people.isEmpty() && bots.isEmpty()) return
        val org = GitHubOrgName.require(deliverySettingsResolver)
        val outcome = taskGitHubIdentityService.onBehalfOfOwner(task) { ask(org, target.repo, prNumber, people, bots, count) }
        when (outcome) {
            is Outcome.TokenProblem -> {
                // Undone, so the next pass tries again; on the card once, as the configured reviewers' request does.
                val detail = reviewRequestTokenProblem(target.repo, outcome.explained)
                if (task.githubTokenError != detail) taskGitHubTroubleService.record(task, detail, failPhase = false)
            }
            is Outcome.NotNow -> logger.warn { "${task.issueKey}/${target.repo}: early reviewers not asked yet — ${outcome.reason}" }
            is Outcome.Done -> {
                target.earlyReviewersRequested = outcome.asked.joinToString(", ")
                report(task, target, outcome, pool.source)
            }
        }
    }

    /**
     * The review monitor's pass: asks every watched pull request of [task] that has not had its early reviewers, and
     * writes what that changed itself — onto the task as it is once the GitHub calls are done, as the review handoff does.
     */
    fun catchUp(task: DeliveryTask) {
        if (!inWindow(task)) return
        val owed = task.repoTargets.filter { it.reviewMonitorActive && it.prUrl != null && it.earlyReviewersRequested == null }
        if (owed.isEmpty()) return
        val before = EARLY_REVIEWERS_FIELDS.capture(task)
        try {
            owed.forEach { requestFor(task, it) }
        } finally {
            if (before.anyChangeIn(task)) taskWriter.update(task.id!!) { fresh -> before.applyChanges(task, fresh) }
        }
    }

    /**
     * The people, then bots down [bots] until [count] of them are asked — each login in a request of its own: GitHub
     * refuses a whole request for one login it will not take, and one bot that is no collaborator of this repository
     * must not cost the others their request. A refused bot's place goes to the next one.
     */
    private fun ask(
        org: String,
        repo: String,
        prNumber: Int,
        people: List<String>,
        bots: List<String>,
        count: Int,
    ): Outcome {
        val askedPeople = mutableListOf<String>()
        val askedBots = mutableListOf<String>()
        val refusals = mutableListOf<String>()
        for ((login, isBot) in people.map { it to false } + bots.map { it to true }) {
            if (isBot && askedBots.size >= count) break
            try {
                // Empty when the login opened the pull request: the client drops the author, and GitHub would refuse it.
                val answer = gitHubClient.requestReviewers(org, repo, prNumber, listOf(login))
                if (isBot) askedBots += answer else askedPeople += answer
            } catch (e: Exception) {
                GitHubAuthTrouble.explain(e, org, repo, TaskGitHubIdentityService.currentTokenOwner())?.let { return Outcome.TokenProblem(it) }
                // A 422 — not a collaborator, a misspelt login — is about this login; anything else (a 5xx, a timeout)
                // is about GitHub right now, and the whole request waits for the next pass.
                if (GitHubAuthTrouble.statusOf(e) !in 400..499) return Outcome.NotNow(e.message ?: e.javaClass.simpleName)
                refusals += "$login: ${GitHubAuthTrouble.answerOf(e) ?: e.message ?: e.javaClass.simpleName}"
            }
        }
        return Outcome.Done(askedPeople, askedBots, refusals)
    }

    /**
     * The bots [repo]'s pull requests get early, and where they come from: those of Bot PR reviewers its entry in Reviewers
     * per repository names, when it names any — a repository keeps to its own bots — else all of Bot PR reviewers.
     */
    private fun botPool(repo: String): BotPool {
        val bots = deliverySettingsResolver.botLogins()
        val named =
            deliverySettingsResolver
                .getStringListMap(DeliverySettingKeys.REPO_REVIEWERS, emptyMap())
                .entries
                .firstOrNull { it.key.trim().equals(repo, ignoreCase = true) }
                ?.value
                .orEmpty()
                .map { it.trim().removePrefix("@") }
                .filter { login -> bots.any { it.trim().removePrefix("@").equals(login, ignoreCase = true) } }
                .distinctBy { it.lowercase() }
        return if (named.isEmpty()) BotPool(bots, "Bot PR reviewers") else BotPool(named, "$repo's entry in Reviewers per repository")
    }

    /** The log's account of [done]: everybody asked — the people leading the task, then the bots and [botSource] — and who was not. */
    private fun report(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        done: Outcome.Done,
        botSource: String,
    ) {
        if (done.asked.isNotEmpty()) {
            val who =
                listOfNotNull(
                    done.people.takeIf { it.isNotEmpty() }?.let { "${it.joinToString(", ")} (leading the task)" },
                    done.bots.takeIf { it.isNotEmpty() }?.let {
                        "${it.joinToString(", ")} (${if (it.size == 1) "a bot" else "bots"}, at random from $botSource)"
                    },
                ).joinToString("; ")
            taskLog.append(task, "\n--- EARLY REVIEWERS ASKED ---\nAsked to review the ${target.repo} pull request: $who\n---\n")
            logger.info { "Asked early reviewers ${done.asked} for ${task.issueKey}/${target.repo}" }
        }
        if (done.refusals.isNotEmpty()) {
            taskLog.append(
                task,
                "\n--- EARLY REVIEWERS NOT ASKED ---\nGitHub would not ask these accounts to review the ${target.repo} pull " +
                    "request:\n${done.refusals.joinToString("\n")}\n---\n",
            )
            logger.warn { "${task.issueKey}/${target.repo}: early reviewers not asked — ${done.refusals.joinToString("; ")}" }
        }
    }

    private fun firstPhase(): DeliveryPhase =
        if (deliverySettingsResolver.getString(DeliverySettingKeys.EARLY_REVIEWERS_PHASE, "").trim().equals("REVIEW", ignoreCase = true)) {
            DeliveryPhase.REVIEW
        } else {
            DeliveryPhase.IMPLEMENT
        }

    private fun portalLogin(): List<String> =
        listOfNotNull(
            deliverySettingsResolver
                .getString(DeliverySettingKeys.BOT_GITHUB_LOGIN, "")
                .trim()
                .removePrefix("@")
                .takeIf { it.isNotEmpty() },
        )

    private sealed interface Outcome {
        /** Every login was tried: [people] and [bots] were asked, [refusals] say who GitHub would not take and why. */
        data class Done(
            val people: List<String>,
            val bots: List<String>,
            val refusals: List<String>,
        ) : Outcome {
            /** Everybody asked, the people first. */
            val asked: List<String> get() = people + bots
        }

        /** The owner's token cannot do it, as [explained] says. */
        data class TokenProblem(
            val explained: String,
        ) : Outcome

        /** GitHub did not answer as it should; the next pass tries again. */
        data class NotNow(
            val reason: String,
        ) : Outcome
    }

    /** The bots early reviewers are picked from, and how the log names where they come from. */
    private data class BotPool(
        val bots: Collection<String>,
        val source: String,
    )

    companion object {
        const val DEFAULT_BOT_COUNT = 2

        /** The logins in [asked], a comma-separated display string as the marks keep them. */
        internal fun logins(asked: String?): List<String> =
            asked
                .orEmpty()
                .split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
    }
}
