package com.synder.cruise.delivery.needshuman.dto

import java.time.Instant

/** A flag the task's card shows above everything else while nobody settled it: why Cruise stopped and waits for a person. */
data class NeedsHumanView(
    val id: String,
    /** The reason's name: REVIEW_ROUND_LIMIT, PR_GROWTH, PLAN_CONFLICT, AGENT_ASKED, QA_AGENT_SILENT. */
    val reason: String,
    /** The reason in words: "Review round limit reached". */
    val title: String,
    val detail: String,
    val repo: String? = null,
    val prNumber: Int? = null,
    /** Who or what raised it: a check's name, or the agent's. */
    val raisedBy: String,
    val raisedAt: Instant?,
)
