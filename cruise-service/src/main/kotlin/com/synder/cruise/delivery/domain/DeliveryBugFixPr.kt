package com.synder.cruise.delivery.domain

import com.synder.cruise.shared.jpa.ProjectScopedEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID
import org.hibernate.annotations.DynamicUpdate

/**
 * One fix PR opened for a [DeliveryBugFix] in a specific repo. The PR's base is the task's current
 * branch ([baseBranch]); [fixBranch] is cut off it. Carries review-monitor state mirroring
 * [DeliveryRepoTarget] so the fix PR can be tracked to approval/merge.
 *
 * Written only through [com.synder.cruise.delivery.service.DeliveryBugFixWriter]; `@DynamicUpdate`, so a session's
 * end and a pass of the monitor that change different columns of the same row no longer undo each other.
 */
@Entity
@Table(name = "delivery_bug_fix_prs")
@DynamicUpdate
class DeliveryBugFixPr(
    @Column(name = "bug_fix_id", nullable = false)
    val bugFixId: UUID,
    @Column(nullable = false, length = 100)
    var repo: String,
    @Column(name = "fix_branch", nullable = false, length = 200)
    var fixBranch: String,
    @Column(name = "base_branch", nullable = false, length = 200)
    var baseBranch: String,
    @Column(name = "pr_url", length = 500)
    var prUrl: String? = null,
    @Column(name = "approval_count", nullable = false)
    var approvalCount: Int = 0,
    /**
     * Who currently approves this fix PR, comma-separated — null until the monitor has read the reviews.
     * The auto-merge needs to know whether a human is among them, not only how many approved.
     */
    @Column(name = "approved_by", columnDefinition = "text")
    var approvedBy: String? = null,
    @Column(name = "review_monitor_active", nullable = false)
    var reviewMonitorActive: Boolean = false,
    @Column(name = "review_comments_handled", nullable = false)
    var reviewCommentsHandled: Int = 0,
    /**
     * The ids of the comments handled on this fix PR, comma-separated, as [DeliveryRepoTarget.reviewHandledCommentIds] keeps
     * them for a task's pull request: null until its comments are read, which seeds them from [reviewCommentsHandled].
     */
    @Column(name = "review_handled_comment_ids", columnDefinition = "text")
    var reviewHandledCommentIds: String? = null,
    /**
     * Review sessions burned on this PR without addressing its comments. Bounds the monitor's comment
     * branch, which would otherwise preempt every other branch forever — its comments count as handled
     * only after a session that succeeded, so a session that cannot start keeps its guard true. Reset by a
     * successful session and by human intervention (Retry, Request changes).
     */
    @Column(name = "review_attempts", nullable = false)
    var reviewAttempts: Int = 0,
    /**
     * People's review comments a fix session was given and did not answer, comma-separated ids: the next session gets
     * each once more, and if it leaves one unanswered too, the portal tells the pull request a person has to answer.
     */
    @Column(name = "review_owed_comment_ids", columnDefinition = "text")
    var reviewOwedCommentIds: String? = null,
    /**
     * CI-fix sessions started on this pull request since its build was last green, or since a person pressed Retry or
     * Request changes. Past `delivery.pr-fix-ci-max-attempts` no more start; one past the limit means the log has said so.
     */
    @Column(name = "ci_fix_attempts", nullable = false)
    var ciFixAttempts: Int = 0,
    @Column(nullable = false)
    var merged: Boolean = false,
    /**
     * When it merged: GitHub's own time for one a person merged, the moment of the portal's merge for the rest. Null on a
     * row merged before the portal recorded it.
     */
    @Column(name = "merged_at")
    var mergedAt: Instant? = null,
    /** Closed on GitHub without being merged — by a person; the portal never closes a fix it is still monitoring. */
    @Column(nullable = false)
    var closed: Boolean = false,
    @Column(name = "last_review_check")
    var lastReviewCheck: Instant? = null,
) : ProjectScopedEntity() {
    /** Neither merged nor closed: still waiting on its review, its build or its merge. */
    fun isOpen(): Boolean = !merged && !closed
}
