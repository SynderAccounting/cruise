package com.synder.cruise.delivery.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.synder.cruise.delivery.domain.DeliveryPhase
import java.time.Instant
import java.util.UUID

// ── QA agent ─────────────────────────────────────────────────────────────────
// No claim and no lease here, unlike IMPLEMENT: a QA report is advisory, single-shot and a human is in
// the loop, so two agents testing the same environment is harmless and the queue machinery would be
// ceremony. If a QA verdict ever owns the DONE gate at scale, the natural move is a QA_RUN execution
// through the same available/claim/result cycle the other kinds use.

/** One task the QA agent may act on: in a QA phase it serves, not yet reported on for that phase. */
data class QaAvailableTask(
    val taskId: UUID,
    val issueKey: String,
    val summary: String,
    /** Which QA phase the task is in — the agent deploys on PREPARATION and reports on any of the three. */
    val phase: DeliveryPhase,
    /** Where it is deployed — the task's own test server, else the configured default. */
    val environment: String?,
    val qaStartedAt: Instant?,
    val repos: List<QaRepoInfo>,
    /** Everything the earlier phases wrote under docs/{issueKey} on the primary branch. */
    val docs: Map<String, String> = emptyMap(),
    /**
     * Every question a QA agent asked on this task, in round order, with the human Jira comments the sync
     * captured as the answer. A task with an OPEN question is not in the queue at all, so what is here has
     * been answered (or was asked on an earlier phase). Empty when nothing was ever asked.
     */
    val clarifications: List<QaClarificationInfo> = emptyList(),
    /** The snapshot of the task's sources the earlier phases read, when they read one — not in the JSON at all otherwise. */
    @get:JsonInclude(JsonInclude.Include.NON_NULL)
    val sources: AgentSourcesRef? = null,
)
