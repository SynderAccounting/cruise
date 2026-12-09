package com.synder.cruise.security.dto

/** Closing the organization: [confirm] is its name, typed exactly. */
data class CloseOrganizationRequest(
    val confirm: String? = null,
)
