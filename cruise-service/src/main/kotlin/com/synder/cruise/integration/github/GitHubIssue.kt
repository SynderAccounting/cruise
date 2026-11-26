package com.synder.cruise.integration.github

/**
 * A GitHub issue, as the project's GitHub intake and a GitHub task's phases read it. [state] is GitHub's word,
 * `open` or `closed`; [labels] are the label names.
 */
data class GitHubIssue(
    val number: Int,
    val title: String,
    val body: String?,
    val state: String,
    val htmlUrl: String?,
    val labels: List<String>,
    val user: String?,
) {
    val open: Boolean get() = state.equals("open", ignoreCase = true)
}
