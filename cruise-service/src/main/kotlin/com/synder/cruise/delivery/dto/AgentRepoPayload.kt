package com.synder.cruise.delivery.dto

data class AgentRepoPayload(
    val repo: String,
    val cloneUrl: String,
    val branch: String,
    val baseBranch: String,
    val prUrl: String? = null,
    val prNumber: Int? = null,
    val docs: Map<String, String> = emptyMap(),
    /** IMPLEMENT: this repository's previous attempt was discarded — reset it to [baseBranch] and start over. */
    val startOver: Boolean = false,
)
