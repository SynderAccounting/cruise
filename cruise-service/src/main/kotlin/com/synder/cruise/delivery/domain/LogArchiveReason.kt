package com.synder.cruise.delivery.domain

/** Why a task's log was replaced whole, and so archived. */
enum class LogArchiveReason {
    /** The task moved on to its next phase. */
    PHASE_MOVED_ON,

    /** The phase started again from a blank page. */
    PHASE_STARTED,

    /** The phase list moved the task to another phase. */
    PHASES_CHANGED,

    /** A full rework started the task over. */
    FULL_REWORK,
}
