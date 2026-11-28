package com.synder.cruise.security.dto

/** Whether an organization is allowed an integration the platform restricts, or may restrict. */
data class OrganizationIntegrationRequest(
    val enabled: Boolean? = null,
)
