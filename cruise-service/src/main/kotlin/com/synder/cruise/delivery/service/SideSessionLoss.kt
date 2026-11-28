package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.domain.PhaseStatus

/** A side session that was lost: the status it borrowed, and its run when one is on record — for the log line. */
data class SideSessionLoss(
    val returnTo: PhaseStatus,
    val run: PhaseExecution?,
) {
    /** The lost session, for a sentence in the task log. */
    val what: String
        get() {
            val kind =
                when (run?.kind) {
                    ExecutionKind.QA_REWORK -> "a QA rework session"
                    ExecutionKind.QA_HANDOVER -> "the QA hand-over session"
                    ExecutionKind.REVIEW_REWORK -> "a review-rework session (PR comments, a CI fix, the review summary or a merge)"
                    else -> "the session running on the task"
                }
            return run?.repo?.let { "$kind on $it" } ?: kind
        }

    /** What starts that work again, for the same log. */
    val startedAgainBy: String
        get() =
            when (run?.kind) {
                ExecutionKind.REVIEW_REWORK ->
                    "The review monitor starts PR-comment, CI and review-summary sessions again while they are still needed; " +
                        "Merge conflicts can be pressed again."
                ExecutionKind.QA_REWORK -> "A QA rework starts again from its button."
                ExecutionKind.QA_HANDOVER -> "Approve starts the hand-over again."
                else -> "A QA phase runs no session of its own."
            }
}
