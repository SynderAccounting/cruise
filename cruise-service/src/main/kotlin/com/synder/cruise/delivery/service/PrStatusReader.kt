package com.synder.cruise.delivery.service

import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.github.GitHubPr
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/** A read failure's message, kept short enough that a person still reads it — not a whole JSON body or HTML page. */
private const val MAX_REASON_CHARS = 300

/** The words a person reads for a failed GitHub read — never null, never a whole error page. */
internal fun readFailureReason(e: Exception): String = (e.message ?: e.javaClass.simpleName).take(MAX_REASON_CHARS)

/**
 * Reads the PR Info of one pull request: whether it is open, merged or closed and whether it conflicts with its
 * base — both from the pull request the caller already fetched — and, while it is open, how many review threads
 * nobody has resolved and the state of its build.
 *
 * The caller fetches the pull request because it has to anyway: the review monitor asks for it on every pass to see
 * whether the review is over, and a second read here would double that. Each of the other two reads stands alone —
 * one failing does not cost the other — and both go out under the portal's token, like the monitor's own reads.
 */
@Component
class PrStatusReader(
    private val gitHubClient: GitHubClient,
) {
    /**
     * The PR Info of [pr] on [org]/[repo], whose head is [branch].
     *
     * `pr == null` means the caller could not read the pull request itself: every signal comes back unknown and
     * [PrStatus.problems] is empty — reporting why is the caller's job, since it is the one that knows why. A
     * merged or closed pull request gives only its [PrStatus.state]; its mergeability, its build and its review
     * threads stopped mattering once review ended, so none of them is read. An open pull request also gets its
     * conflicts, read from [pr] itself, and, each on its own so one failing never costs the other, its CI state
     * and how many review threads nobody has resolved.
     *
     * The result is meant for [PrStatus.applyTo]: it replaces the target's previous snapshot outright, it is
     * never merged into it.
     */
    fun read(
        org: String,
        repo: String,
        branch: String,
        pr: GitHubPr?,
    ): PrStatus {
        if (pr == null) return PrStatus(state = null, conflicts = null, unresolvedThreads = null, ciState = null)
        val state =
            when {
                pr.merged -> PrState.MERGED
                pr.state == "closed" -> PrState.CLOSED
                else -> PrState.OPEN
            }
        // A merged or closed pull request shows only that on the card; its mergeability, build and threads no longer matter.
        if (state != PrState.OPEN) return PrStatus(state, conflicts = null, unresolvedThreads = null, ciState = null)
        // GitHub works mergeability out in the background and answers null until it has: "not known", never "no".
        val conflicts = pr.mergeable?.let { !it }
        val subject = "$repo PR #${pr.number}"
        val problems = mutableListOf<String>()
        val ciState = readOrNull(subject, "CI", problems) { gitHubClient.getCiState(org, repo, branch) }
        val threads =
            readOrNull(subject, "review threads", problems) { gitHubClient.countUnresolvedReviewThreads(org, repo, pr.number) }
        return PrStatus(state, conflicts, threads, ciState, problems)
    }

    private fun <T> readOrNull(
        subject: String,
        what: String,
        problems: MutableList<String>,
        read: () -> T,
    ): T? =
        try {
            TaskGitHubIdentityService.asPortal(read)
        } catch (e: Exception) {
            // GitHub's error bodies can be a whole JSON document or, on a 5xx, an HTML page; a person reads this line.
            val line = "$subject: could not read $what: ${readFailureReason(e)}"
            logger.warn { line }
            problems += line
            null
        }
}
