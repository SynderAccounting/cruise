package com.synder.cruise.security.dto

/**
 * What a confirmation link did: [status] `VERIFIED` — the address confirmed and the password chosen set — or
 * `ALREADY_VERIFIED` when the address was confirmed before, its password left as it was.
 */
data class VerifyEmailResponse(
    val status: String,
    val email: String,
)
