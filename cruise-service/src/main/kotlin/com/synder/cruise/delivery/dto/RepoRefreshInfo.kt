package com.synder.cruise.delivery.dto

/** Last `git fetch origin` result for a repo (null if never refreshed). */
data class RepoRefreshInfo(
    val lastFetchedAt: String?,
    val status: String?,
    val error: String?,
)
