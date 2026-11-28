package com.synder.cruise.delivery.dto

import java.time.Instant

data class QaAgentResultRequest(
    /** PASSED, FAILED, NEED_HUMAN or NEED_CLARIFICATION — see [com.synder.cruise.delivery.domain.QaVerdict]. */
    val resolution: String,
    val summary: String? = null,
    /** The question, for NEED_CLARIFICATION only: required there (422 without it), ignored elsewhere. */
    val question: String? = null,
    /**
     * Who the question is for, NEED_CLARIFICATION only: `PO` (business logic — what the feature should do) or
     * `MENTOR` (QA / implementation — the issue's assignee). Omitted = the mentor. Anything else is 422.
     */
    val askTo: String? = null,
    val document: QaResultDocument? = null,
    val checks: List<QaCheckResult> = emptyList(),
    val environment: String? = null,
    val startedAt: Instant? = null,
    val finishedAt: Instant? = null,
    val artifactUrls: List<String> = emptyList(),
    /**
     * The bugs a FAILED report found, filed on a task made in Cruise as its acceptance bugs and fixed
     * by the bug-fix flow. A Jira task's bugs are filed in Jira, as its sub-issues: listed here, they are ignored.
     */
    val bugs: List<QaBugReport> = emptyList(),
)
