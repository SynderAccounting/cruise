package com.synder.cruise.delivery.dto

// ── Analyst agent (RESEARCH / DESIGN / PLAN) ──────────────────────────────────
// Claimed and leased like IMPLEMENT — analysis takes hours and two agents writing one document is
// waste, not redundancy — but the deliverable is a document rather than a pull request, so the work
// order carries no PR rules and the result carries text. The agent never touches git: it reads the
// repositories (its own clone, its own credentials) and hands the document back, and the portal writes
// and commits it exactly where a local session would have.

/** One repository in scope. Read-only to the agent: nothing it does reaches this branch. */
data class AnalystRepoPayload(
    val repo: String,
    val cloneUrl: String,
    /** The task's branch. It may not exist yet on origin — clone [baseBranch] and read that. */
    val branch: String,
    val baseBranch: String,
    /** What the earlier phases wrote under docs/{issueKey} for this repository. */
    val docs: Map<String, String> = emptyMap(),
)
