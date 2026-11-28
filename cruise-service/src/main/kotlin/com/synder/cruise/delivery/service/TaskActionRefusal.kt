package com.synder.cruise.delivery.service

import org.springframework.http.HttpStatus

/**
 * Why an action on a task was refused — Merge, Close as done, or any action [TaskActionGuard] holds back: a status, the
 * reason's [code] for the pages, and a sentence a person can act on. Answered in the coded refusal shape, `{message, code}`
 * ([com.synder.cruise.shared.controller.ErrorHandlingControllerAdvice]).
 */
class TaskActionRefusal(
    val status: HttpStatus,
    val code: String,
    override val message: String,
) : RuntimeException(message) {
    companion object {
        const val NOT_LEAD = "NOT_LEAD"
        const val MERGE_OFF = "MERGE_OFF"
        const val NOT_MERGEABLE_NOW = "NOT_MERGEABLE_NOW"
        const val PR_NOT_READY = "PR_NOT_READY"
        const val NO_GITHUB_TOKEN = "NO_GITHUB_TOKEN"
        const val GITHUB_REFUSED = "GITHUB_REFUSED"
        const val CLOSE_NOT_ALLOWED = "CLOSE_NOT_ALLOWED"
        const val REASON_REQUIRED = "REASON_REQUIRED"
        const val ALREADY_DONE = "ALREADY_DONE"

        /** No project role: the caller only looks ([TaskActionPermission.VIEW_ONLY]). */
        const val VIEW_ONLY = "VIEW_ONLY"

        /** A Product Owner on a task in Review or past it ([TaskActionPermission.BEFORE_REVIEW_ONLY]). */
        const val BEFORE_REVIEW_ONLY = "BEFORE_REVIEW_ONLY"

        fun forbidden(
            code: String,
            message: String,
        ) = TaskActionRefusal(HttpStatus.FORBIDDEN, code, message)

        fun conflict(
            code: String,
            message: String,
        ) = TaskActionRefusal(HttpStatus.CONFLICT, code, message)
    }
}
