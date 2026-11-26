package com.synder.cruise.delivery.github.webhook

/** What a completed connection did, by GitHub account: [connected] to this organization, already [elsewhere], or [skipped]. */
data class GitHubAppConnected(
    val status: GitHubAppStatus,
    val connected: List<String>,
    /** Installations connected to another organization: left there. */
    val elsewhere: List<String>,
    /** Installations on an account no project of the organization takes its GitHub organization from: not connected. */
    val skipped: List<String>,
)
