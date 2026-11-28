package com.synder.cruise.delivery.service

/** Which GitHub identity a run got, for the task log and the card; [fallbackToBot] is worth a WARN in the server log. */
data class GitHubIdentityNote(
    val text: String,
    val fallbackToBot: Boolean,
)
