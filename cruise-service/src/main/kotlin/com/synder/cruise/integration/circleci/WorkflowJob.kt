package com.synder.cruise.integration.circleci

data class WorkflowJob(
    val id: String,
    val name: String,
    val status: String,
    val approvalRequestId: String? = null,
    /** The per-project build number — the id the v2 job-details and tests endpoints key on. */
    val jobNumber: Long? = null,
)
