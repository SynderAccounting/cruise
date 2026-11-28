package com.synder.cruise.delivery.dto

/** One run of the project's GitHub intake: what it took from the labelled open issues of its repositories. */
data class GitHubSyncResult(
    val created: Int,
    /** Issues that turned out to be an existing task's work and were linked to it. */
    val linked: Int,
    /** Issues some task has already. */
    val skipped: Int,
    val total: Int,
    /** The label the intake looked for; null when it took every open issue. */
    val label: String?,
    /** The repositories it looked in. */
    val repos: List<String>,
    /** What it left for a person: an issue several tasks claim, a repository it could not read. */
    val warnings: List<String> = emptyList(),
)
