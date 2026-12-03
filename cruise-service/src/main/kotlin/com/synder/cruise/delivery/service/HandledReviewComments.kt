package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryBugFixPr
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.github.GitHubReviewComment

/**
 * The review comments of a pull request the portal has handled — answered by a session, handed to an agent's round, or set
 * aside as noise or as the portal's own replies — kept by id: a comment is new while its id is not among them. For the task
 * pull requests' monitor, an external agent's rounds and the QA bug-fix pull requests alike.
 *
 * They were known by a count before, an index into the comments as [GitHubClient.getPrReviewComments] lists them, oldest
 * first: deleting an older comment shifted it, and the next new comment was skipped without a word. The count
 * (`reviewCommentsHandled`) is still written where it always was, so the code from before the ids, run again, still reads
 * the rows right.
 *
 * Seeding. A pull request that keeps no ids yet (null: its row is older than the ids) takes its count's word one last
 * time: the first so many of its comments, in the order the count counted them, are handled, and any after them are new.
 * The first read keeps that as ids, on the row as it is then and from the count the row holds then, even when it is none
 * ([NONE]); from then on the ids alone decide. So every comment there when the ids began stays handled and is never handed
 * out again, a comment posted around the deploy, past the count, is new, and a comment deleted afterwards shifts nothing.
 * Only a read seeds: a session's end or an agent's round landing on a row that keeps no ids leaves it to its count, which
 * the same write moves, and the next read seeds from that.
 *
 * A pull request a target takes on later starts with none handled ([onPullRequest]), whatever the count says: that count
 * was kept for the one before.
 */
internal object HandledReviewComments {
    /** What a pull request with none of its comments handled keeps: empty, which is not null — null is seeded from the count. */
    const val NONE = ""

    /** The ids [kept] holds; none for null. */
    fun idsOf(kept: String?): Set<Long> =
        kept
            ?.split(',')
            ?.mapNotNull { it.trim().toLongOrNull() }
            ?.toSet()
            .orEmpty()

    /** [ids] as they are kept: comma-separated, ascending; [NONE] for none. */
    fun keep(ids: Collection<Long>): String = ids.distinct().sorted().joinToString(",")

    /**
     * The ids handled among [comments], a pull request's comments as [GitHubClient.getPrReviewComments] lists them: what
     * [kept] holds, or — none kept yet — the first [counted] of them, which the count said were handled.
     */
    fun handled(
        kept: String?,
        counted: Int,
        comments: List<GitHubReviewComment>,
    ): Set<Long> = if (kept == null) comments.take(counted).mapTo(mutableSetOf()) { it.id } else idsOf(kept)

    /** What [kept] holds with [ids] handled as well. None kept yet stays so: only a read seeds, from the count moved alongside. */
    fun adding(
        kept: String?,
        ids: Collection<Long>,
    ): String? = kept?.let { keep(idsOf(it) + ids) }

    /**
     * Every one of [comments], all of one read of [target]'s pull request, is handled: the count is theirs, as it always was,
     * and their ids join the kept ones. A target that keeps none yet is seeded with them: all of a read holds every comment
     * of it the count could name.
     */
    fun allHandled(
        target: DeliveryRepoTarget,
        comments: List<GitHubReviewComment>,
    ) {
        target.reviewCommentsHandled = comments.size
        target.reviewHandledCommentIds = keep(idsOf(target.reviewHandledCommentIds) + comments.map { it.id })
    }

    /** [allHandled] for a QA bug-fix pull request. */
    fun allHandled(
        pr: DeliveryBugFixPr,
        comments: List<GitHubReviewComment>,
    ) {
        pr.reviewCommentsHandled = comments.size
        pr.reviewHandledCommentIds = keep(idsOf(pr.reviewHandledCommentIds) + comments.map { it.id })
    }

    /**
     * The ids handled among [comments], [target]'s pull request as a pass of the review monitor read it. A target that keeps
     * none yet is seeded first, on the task as it is now ([MonitorWrites]); [target], the pass's copy, then holds what the
     * task keeps. One whose pull request was replaced meanwhile keeps nothing, and the pass decides on its copy's count.
     */
    fun handledOn(
        target: DeliveryRepoTarget,
        comments: List<GitHubReviewComment>,
        writes: MonitorWrites,
    ): Set<Long> {
        if (target.reviewHandledCommentIds == null) {
            writes.write { fresh ->
                val now = fresh.repoTargets.find { sameTarget(it, target) } ?: return@write
                if (now.reviewHandledCommentIds == null) now.reviewHandledCommentIds = keep(handled(null, now.reviewCommentsHandled, comments))
                target.reviewHandledCommentIds = now.reviewHandledCommentIds
            }
        }
        return handled(target.reviewHandledCommentIds, target.reviewCommentsHandled, comments)
    }

    /** [handledOn] for QA bug-fix pull request [pr], seeded on its row as it is now ([DeliveryBugFixWriter]). */
    fun handledOn(
        pr: DeliveryBugFixPr,
        comments: List<GitHubReviewComment>,
        writer: DeliveryBugFixWriter,
    ): Set<Long> {
        val id = pr.id
        if (pr.reviewHandledCommentIds == null && id != null) {
            writer.updatePr(id) { row ->
                if (row.reviewHandledCommentIds == null) row.reviewHandledCommentIds = keep(handled(null, row.reviewCommentsHandled, comments))
                pr.reviewHandledCommentIds = row.reviewHandledCommentIds
            }
        }
        return handled(pr.reviewHandledCommentIds, pr.reviewCommentsHandled, comments)
    }

    /**
     * A pass of the review monitor has nothing to hand out among [comments], [target]'s pull request as it read them: every
     * one is handled ([allHandled]), on the pass's copy and on the task as it is now, whose ids are added to, never written
     * over with the copy's.
     */
    fun consumedOn(
        target: DeliveryRepoTarget,
        comments: List<GitHubReviewComment>,
        writes: MonitorWrites,
    ) {
        allHandled(target, comments)
        writes.write { fresh -> fresh.repoTargets.find { sameTarget(it, target) }?.let { allHandled(it, comments) } }
    }

    /**
     * An external agent's round of review fixes on [target] came back. What it was queued with is handled: [ids], or — a
     * round queued before ids were kept — the first [count] of [comments], as that count meant them; the count moves to
     * [count], as it always did. [comments] is the pull request as read now, null when it could not be read. Answers the
     * comments that were new until now: their authors are asked to look again.
     */
    fun roundAnswered(
        target: DeliveryRepoTarget,
        count: Int,
        ids: List<Long>?,
        comments: List<GitHubReviewComment>?,
    ): List<GitHubReviewComment> {
        val before = comments?.let { handled(target.reviewHandledCommentIds, target.reviewCommentsHandled, it) }.orEmpty()
        target.reviewCommentsHandled = count
        target.reviewHandledCommentIds = adding(target.reviewHandledCommentIds, ids ?: comments?.take(count)?.map { it.id }.orEmpty())
        return comments.orEmpty().filterNot { it.id in before }
    }

    /**
     * [target] takes [prUrl] as its pull request. Another one than it had — not its own spelt otherwise — has none of its
     * comments handled, whatever the count says: that count was kept for the one before.
     */
    fun onPullRequest(
        target: DeliveryRepoTarget,
        prUrl: String,
    ) {
        if (PrUrls.numberOf(prUrl) != PrUrls.numberOf(target.prUrl)) target.reviewHandledCommentIds = NONE
    }

    /** The task's copy of the target a pass read: the same repository and the same pull request. */
    private fun sameTarget(
        candidate: DeliveryRepoTarget,
        target: DeliveryRepoTarget,
    ): Boolean = candidate.repo == target.repo && candidate.prUrl == target.prUrl
}
