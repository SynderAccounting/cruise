package com.synder.cruise.security.dto

/**
 * What a person may change about themselves: their name. No role — a project's roles are given on its People page, and a
 * `role` an old client still sends is ignored. Tokens go through the tokens endpoint.
 */
data class UpdateProfileRequest(
    val firstName: String? = null,
    val lastName: String? = null,
)
