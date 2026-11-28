package com.synder.cruise.delivery.github.webhook

/** One installation of the app a user token reaches: its id, and the account — organization or user — it is installed on. */
data class GitHubAppInstallationRef(
    val installationId: Long,
    val login: String,
    val type: String?,
)
