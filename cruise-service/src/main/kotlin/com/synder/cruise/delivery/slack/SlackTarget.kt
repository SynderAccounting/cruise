package com.synder.cruise.delivery.slack

import com.synder.cruise.tenancy.Tenant
import java.util.UUID

/** Where a Slack request of an organization goes: its Slack project, and the [tenant] everything about it runs as. */
data class SlackTarget(
    val organizationName: String,
    val projectId: UUID,
    val projectName: String,
    val tenant: Tenant,
)
