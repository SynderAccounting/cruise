package com.synder.cruise.delivery.dto

import java.time.Instant

data class RepoTargetInfo(
    val repo: String,
    val branch: String,
    val branchCreated: Boolean,
    val prUrl: String?,
    val reviewMonitorActive: Boolean,
    val approvalCount: Int,
    /**
     * How many of those approvals are not from a configured bot account. The card shows it because the count
     * alone no longer explains why a task is holding: approvals can be complete and still all be bots'.
     */
    val humanApprovalCount: Int,
    val lastReviewCheck: Instant?,
    val reviewCommentsHandled: Int,
    val reviewersRequested: String?,
    /** The reviewers the external agent recommended for this pull request — see [DeliveryRepoTarget.recommendedReviewers]. */
    val recommendedReviewers: String? = null,
    /**
     * The card's PR Info, as the review monitor or the card's Refresh last read it: OPEN, MERGED or CLOSED; whether
     * the branch conflicts with its base; how many review threads nobody has resolved; and the head's CI state
     * (SUCCESS, FAILURE, PENDING, NONE). Null in any of them is "not known".
     */
    val prState: String? = null,
    val prConflicts: Boolean? = null,
    val prUnresolvedThreads: Int? = null,
    val prCiState: String? = null,
    /** The review rounds the pull request has had, as the review monitor last counted them; null until counted. */
    val prReviewRounds: Int? = null,
    /** How many it may have now: the project's limit, again for each time a person let Cruise go on past it. */
    val reviewRoundsAllowed: Int? = null,
    /**
     * Why this pull request may not be merged from Cruise now, as the last check saw it; null when it is ready, and whenever the
     * task offers the caller no merge ([DeliveryTaskResponse.mergeEnabled]).
     */
    val mergeRefusal: String? = null,
)
