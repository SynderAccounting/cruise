package com.synder.cruise.delivery.domain

import com.synder.cruise.shared.jpa.ProjectScopedEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID
import org.hibernate.annotations.DynamicUpdate

/** `@DynamicUpdate` for the same reason as [DeliveryTask]: a managed change writes only the columns it changed. */
@Entity
@Table(name = "delivery_repo_targets")
@DynamicUpdate
class DeliveryRepoTarget(
    @Column(name = "task_id", nullable = false)
    val taskId: UUID,
    @Column(nullable = false, length = 100)
    var repo: String,
    @Column(nullable = false, length = 200)
    var branch: String,
    @Column(name = "branch_created", nullable = false)
    var branchCreated: Boolean = false,
    @Column(name = "pr_url", length = 500)
    var prUrl: String? = null,
    @Column(name = "review_monitor_active", nullable = false)
    var reviewMonitorActive: Boolean = false,
    @Column(name = "approval_count", nullable = false)
    var approvalCount: Int = 0,
    /**
     * Who currently approves this target's pull request, comma-separated — null until the monitor has read
     * the reviews. Stored next to [approvalCount] because the count alone cannot answer whether a human
     * approved, and the bot list it is measured against changes independently of it.
     */
    @Column(name = "approved_by", columnDefinition = "text")
    var approvedBy: String? = null,
    @Column(name = "last_review_check")
    var lastReviewCheck: Instant? = null,
    @Column(name = "review_comments_handled", nullable = false)
    var reviewCommentsHandled: Int = 0,
    /**
     * The ids of the comments handled on this target's pull request, comma-separated: answered, set aside, or handed to an
     * agent's round. A comment whose id is not among them is new (`HandledReviewComments`). Null until the pull request's
     * comments are read, which seeds them from [reviewCommentsHandled], the count they were known by before and which is
     * still written; empty when none is handled.
     */
    @Column(name = "review_handled_comment_ids", columnDefinition = "text")
    var reviewHandledCommentIds: String? = null,
    @Column(name = "review_doc_generated", nullable = false)
    var reviewDocGenerated: Boolean = false,
    @Column(name = "review_doc_attempts", nullable = false)
    var reviewDocAttempts: Int = 0,
    /**
     * This target's review.md came from an external agent's round of review fixes, so the end of Review needs
     * no summary session for it — the agent's document is the phase's. Cleared when the pull request changes,
     * by a full rework, and when a local session takes a round: the agent's document no longer covers the
     * review then.
     */
    @Column(name = "review_doc_from_agent", nullable = false)
    var reviewDocFromAgent: Boolean = false,
    /**
     * Who has been asked to review this target's pull request, as a display string — null until somebody has.
     * The portal requests review once per pull request (see `ReviewHandoffService`), so this doubles as the
     * "already asked" mark; it is cleared when the target gets a different pull request.
     */
    @Column(name = "reviewers_requested", length = 500)
    var reviewersRequested: String? = null,
    /**
     * A Full rework threw this repository's previous attempt away while an external agent owned it. The branch and
     * the pull request were left alone on purpose: the next IMPLEMENT either hands the start-over to the agent
     * (FULL_REWORK, on the same branch and pull request) or, when IMPLEMENT has become local, tears them down
     * right before it starts. Cleared by whichever of the two happens.
     */
    @Column(name = "attempt_discarded", nullable = false)
    var attemptDiscarded: Boolean = false,
    /**
     * The card's PR Info — what the review monitor, or the card's Refresh, last read about this target's pull
     * request (see `PrStatusReader`): OPEN, MERGED or CLOSED; whether the branch conflicts with its base; how many
     * review threads nobody has resolved; and the head's CI state, a `CiState` name. Names rather than enums, so
     * this entity stays free of service and integration types. `null` in any of them is "not known" — never read,
     * GitHub had not worked it out yet, or the read failed.
     */
    @Column(name = "pr_state", length = 16)
    var prState: String? = null,
    @Column(name = "pr_conflicts")
    var prConflicts: Boolean? = null,
    @Column(name = "pr_unresolved_threads")
    var prUnresolvedThreads: Int? = null,
    @Column(name = "pr_ci_state", length = 16)
    var prCiState: String? = null,
    /** The review rounds the pull request has had, as the review monitor last counted them ([com.synder.cruise.delivery.needshuman.service.ReviewRounds]). */
    @Column(name = "pr_review_rounds")
    var prReviewRounds: Int? = null,
    /**
     * People's review comments a session was given and did not answer, comma-separated ids: the next pass hands each out
     * once more, and if that session leaves it unanswered too, the portal tells the pull request a person has to answer.
     * They count as handled ([reviewHandledCommentIds]) all the same. Written only where a session ends.
     */
    @Column(name = "review_owed_comment_ids", columnDefinition = "text")
    var reviewOwedCommentIds: String? = null,
    /**
     * The reviewers an external agent recommended for this repository's pull request, as [RecommendedReviewers] stores
     * them. Asked next to the configured reviewers when the task enters Review, and newly recommended ones on a review
     * round's result; [reviewersRequested] says who has been asked. Replaced by each result that sends it.
     */
    @Column(name = "recommended_reviewers", columnDefinition = "text")
    var recommendedReviewers: String? = null,
    /**
     * Local CI-fix sessions started on this pull request since its build was last green, or since a person asked for
     * changes on this repository. Past `delivery.pr-fix-ci-max-attempts` no more start — one past the limit means the log
     * has said so.
     */
    @Column(name = "ci_fix_attempts", nullable = false)
    var ciFixAttempts: Int = 0,
    /**
     * Who was asked to review this target's pull request early — the review bots and the task's people, as soon as the pull
     * request opens (see `EarlyReviewersService`) — comma-separated. Null until that is done, which is what the review monitor's
     * pass retries on; empty when it was done and nobody could be asked. Forgotten with the pull request.
     */
    @Column(name = "early_reviewers_requested", length = 500)
    var earlyReviewersRequested: String? = null,
) : ProjectScopedEntity() {
    /**
     * Drops what the portal knew about one pull request: the PR Info snapshot and the answers it still owes there. Wherever
     * [prUrl] is replaced or cleared they go with it — otherwise the card would show the old pull request's conflicts and
     * build next to the new one's link until the monitor's next pass, and its unanswered comments would be looked for on
     * the new one.
     */
    fun forgetPrStatus() {
        prState = null
        prConflicts = null
        prUnresolvedThreads = null
        prCiState = null
        prReviewRounds = null
        reviewOwedCommentIds = null
        recommendedReviewers = null
        ciFixAttempts = 0
        earlyReviewersRequested = null
    }
}
