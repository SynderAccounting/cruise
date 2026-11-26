package com.synder.cruise.delivery.github.webhook

import java.util.UUID

/** A Connect the GitHub App on its way to GitHub and back: the organization it connects, and the manager who started it. */
data class GitHubAppConnectIntent(
    val orgId: UUID,
    val email: String,
)
