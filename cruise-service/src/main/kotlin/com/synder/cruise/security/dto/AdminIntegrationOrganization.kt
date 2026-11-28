package com.synder.cruise.security.dto

/** An organization with settings of an integration, and whether it is allowed it should the platform restrict it. */
data class AdminIntegrationOrganization(
    val id: String,
    val name: String,
    val enabled: Boolean,
)
