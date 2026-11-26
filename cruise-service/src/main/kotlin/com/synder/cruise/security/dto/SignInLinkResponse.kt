package com.synder.cruise.security.dto

/** Where the browser goes to link a service: the service's sign-in, carrying a one-time code. */
data class SignInLinkResponse(
    val url: String,
)
