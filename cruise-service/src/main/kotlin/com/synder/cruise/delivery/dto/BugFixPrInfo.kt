package com.synder.cruise.delivery.dto

data class BugFixPrInfo(
    val repo: String,
    val prUrl: String?,
    val merged: Boolean,
    /** Closed on GitHub without being merged. */
    val closed: Boolean = false,
    val approvalCount: Int,
    /** How many of those approvals are not a configured bot's — the auto-merge needs one of these. */
    val humanApprovalCount: Int,
)
