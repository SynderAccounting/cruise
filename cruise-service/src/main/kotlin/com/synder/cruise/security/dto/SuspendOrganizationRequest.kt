package com.synder.cruise.security.dto

/** Why an organization is suspended: kept with it, 1 to 500 characters. */
data class SuspendOrganizationRequest(
    val reason: String? = null,
)
