package com.synder.cruise.delivery.github.webhook

/** What Organization settings → GitHub shows of the GitHub App. */
data class GitHubAppStatus(
    /** Whether Connect the GitHub App can be offered on this server: its GitHub App and webhook are set up. */
    val available: Boolean,
    /** Where the app is installed on a GitHub account (Platform settings → Integrations); null when not set. */
    val installUrl: String?,
    val installations: List<GitHubAppInstallationView>,
)
