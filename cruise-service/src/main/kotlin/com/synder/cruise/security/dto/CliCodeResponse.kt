package com.synder.cruise.security.dto

/** A one-time code the Cruise CLI's loopback redeems at `/api/auth/oauth2/exchange` for the person's tokens. */
data class CliCodeResponse(
    val code: String,
)
