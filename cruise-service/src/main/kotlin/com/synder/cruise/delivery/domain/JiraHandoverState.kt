package com.synder.cruise.delivery.domain

/** How a QA hand-over attempt ended, or that it has not yet. */
enum class JiraHandoverState {
    /** A local session or an agent is working the fields out; the task waits in its phase, RUNNING. */
    RUNNING,

    /** It ended without the fields written: the reason is on the attempt, and the task waits for approval again. */
    FAILED,

    /** The fields are on the Jira issue and the task moved on. */
    WRITTEN,
}
