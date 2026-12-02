package com.synder.cruise.skills.dto

/**
 * Whether a session of the organization can run Claude on this server — and so use a skill installed for it: [ready], or
 * the [problem] that keeps it from it, in one sentence that says where to fix it.
 */
data class ClaudeReadinessResponse(
    val ready: Boolean,
    val problem: String?,
)
