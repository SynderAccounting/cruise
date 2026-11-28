package com.synder.cruise.security.dto

/** One service a person can sign in with, as My Profile's Sign-in methods shows it. */
data class SignInMethodResponse(
    val provider: String,
    /** Whether the account is linked to an account of the service. */
    val linked: Boolean,
    /** What the service calls them: the GitHub login, the Atlassian or Google address; null while not linked. */
    val name: String?,
    val linkedAt: java.time.Instant?,
    val lastUsedAt: java.time.Instant?,
    /** Whether Unlink is offered: never for Google, which signs in by the address itself, nor for the last way in. */
    val canUnlink: Boolean,
)
