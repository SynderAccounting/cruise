package com.synder.cruise.delivery.domain

/** Outcome of the autopilot's QA deploy attempt; null until the autopilot reaches the QA phase. */
enum class QaAutoDeployStatus {
    /** The QA app accepted the request — it owns the deployment and the Jira flow from here. */
    REQUESTED,

    /** The QA app refused (no free server, auth, …). The task waits for a human to press Start QA. */
    FAILED,

    /** Not attempted: the Test Server connection is not set up. */
    SKIPPED,
}
