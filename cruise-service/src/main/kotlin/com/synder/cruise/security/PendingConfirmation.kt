package com.synder.cruise.security

/** A sign-in through a service that does not vouch for its address — Atlassian — waiting for the mailed link to be opened. */
data class PendingConfirmation(
    val profile: ProviderProfile,
    val email: String,
)
