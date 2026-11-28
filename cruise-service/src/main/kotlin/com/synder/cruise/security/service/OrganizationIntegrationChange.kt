package com.synder.cruise.security.service

import com.synder.cruise.security.dto.AdminOrganizationIntegration

/** An organization allowed an integration or not: the organization's name, and the integration as its page shows it. */
data class OrganizationIntegrationChange(
    val organization: String,
    val integration: AdminOrganizationIntegration,
)
