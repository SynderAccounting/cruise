package com.synder.cruise.delivery.github.webhook

import java.time.Instant

data class GitHubAppInstallationView(
    val installationId: Long,
    val account: String,
    val accountType: String?,
    val connectedBy: String?,
    val connectedAt: Instant,
)
