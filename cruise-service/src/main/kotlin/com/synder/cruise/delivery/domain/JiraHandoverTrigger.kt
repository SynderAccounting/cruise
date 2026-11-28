package com.synder.cruise.delivery.domain

/** What started a QA hand-over — what its end does once the fields are written. */
enum class JiraHandoverTrigger {
    /** A person's Approve, or their texts filled in by hand: the issue follows their decision whatever auto-transitions say. */
    APPROVE,

    /** A person's Approve & Run Next: as [APPROVE], and the next phase's automatic start follows the move. */
    APPROVE_AND_RUN_NEXT,

    /** The review monitor's autopilot: the Jira issue moves only while auto-transitions are on, as it always did. */
    AUTOPILOT,
}
