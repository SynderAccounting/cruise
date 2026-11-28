package com.synder.cruise.delivery.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.synder.cruise.delivery.domain.ExecutionMode
import java.util.UUID

data class AnalystClaimResponse(
    val executionId: UUID,
    val attempt: Int,
    /** RESEARCH, DESIGN or PLAN — what to produce, and which prior documents are already in [repos]. */
    val phase: String,
    val task: AgentTaskPayload,
    val repos: List<AnalystRepoPayload>,
    val jira: AgentJiraPayload?,
    val rules: AnalystRulesPayload,
    val lease: AgentLeasePayload,
    /** INITIAL, REQUEST_CHANGES or FULL_REWORK — what to do with the document already there. */
    val mode: String = ExecutionMode.INITIAL.name,
    /** What a rework is asked to address; null on INITIAL. */
    val feedback: AgentFeedback? = null,
    /** A chat brief a first start carries; null otherwise. */
    val brief: String? = null,
    /** The snapshot of the task's sources, when its phases read it — not in the JSON at all otherwise. */
    @get:JsonInclude(JsonInclude.Include.NON_NULL)
    val sources: AgentSourcesRef? = null,
)
