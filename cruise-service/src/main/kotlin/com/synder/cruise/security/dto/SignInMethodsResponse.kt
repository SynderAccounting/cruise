package com.synder.cruise.security.dto

/** The ways into a person's account: a password, and each service the portal signs in with. */
data class SignInMethodsResponse(
    val hasPassword: Boolean,
    val methods: List<SignInMethodResponse>,
)
