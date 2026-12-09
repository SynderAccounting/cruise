package com.synder.cruise.integration.github

/** A review of a pull request, or a comment on its code: who wrote it, whether GitHub calls that account a bot, what it says. */
data class GitHubActivity(
    val login: String,
    val bot: Boolean,
    val body: String,
)
