package com.synder.cruise.delivery.dto

data class RepoStatus(
    val repo: String,
    val state: RepoState,
    val localPath: String,
    val agentsFile: AgentsFileInfo? = null,
    val refresh: RepoRefreshInfo? = null,
)
