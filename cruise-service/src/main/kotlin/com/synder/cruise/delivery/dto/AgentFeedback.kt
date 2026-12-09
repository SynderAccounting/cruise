package com.synder.cruise.delivery.dto

import java.time.Instant

/**
 * What a rework is asked to address. Stored as JSON on the run (`phase_executions.payload_feedback`) and sent to the
 * agent as `feedback`; null on an INITIAL run.
 */
data class AgentFeedback(
    val source: FeedbackSource,
    /**
     * OPERATOR: the request (null for a Full rework without a comment). BRIEF: a text a phase start was handed on work
     * that already exists. CI: the failure digest. Null for PR_COMMENTS — see [comments].
     */
    val text: String? = null,
    /** The portal user who asked; null unless [source] is OPERATOR. */
    val author: String? = null,
    val requestedAt: Instant? = null,
    /** The repositories the request is about; null means every repository of the work order. */
    val repos: List<String>? = null,
    /** PR_COMMENTS: the review comments to address — each with its id, author, file, body, isBot and weight. */
    val comments: List<Map<String, Any?>>? = null,
    /** A review round's task scope — the block a local review session is given to judge comments against. */
    val scope: String? = null,
    /** CI: the head commit the round was asked about — there is one CI round per commit. */
    val ciHeadSha: String? = null,
    /** The task's earlier change requests, newest first — context, not the assignment. */
    val previous: List<PreviousRequest> = emptyList(),
    /** PR_COMMENTS: which review round of the pull request this is, when the project counts them — every reply says so. */
    val round: Int? = null,
    /** PR_COMMENTS: how many rounds the pull request may have now; at the last one Cruise stops for a person. */
    val maxRounds: Int? = null,
)
