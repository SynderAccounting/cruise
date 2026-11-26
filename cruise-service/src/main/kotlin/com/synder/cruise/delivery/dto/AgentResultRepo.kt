package com.synder.cruise.delivery.dto

/**
 * One repository's outcome. On IMPLEMENT: the pull request opened, or why the repository needed no change. On
 * a review round: the pull request the fixes were pushed to — the existing one — or why nothing was pushed.
 */
data class AgentResultRepo(
    val repo: String,
    val prUrl: String? = null,
    val noChangeReason: String? = null,
    /**
     * Who should review this repository's pull request, in the agent's judgement: GitHub logins, comma-separated, or
     * empty. Asked next to the reviewers the settings name; never instead of them.
     */
    val recommendedReviewers: String? = null,
)
