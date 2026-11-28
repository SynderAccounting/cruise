package com.synder.cruise.delivery.dto

/**
 * One progress message on the project's repository initialisation topic, `/topic/project/{projectId}/delivery/repo-init`.
 * type = "progress" (repo + status set) or "finished" (summary set).
 */
data class RepoInitProgressEvent(
    val type: String,
    val repo: String? = null,
    val status: RepoInitStepStatus? = null,
    val message: String? = null,
    val summary: RepoInitSummary? = null,
)
