package com.synder.cruise.security.service

import java.util.UUID

/**
 * Published when organization [orgId] is closed: its last member left it, so it is ARCHIVED and its projects archived
 * ([MembershipRemovalService.leave]). Inside the change's transaction — listeners act once it commits, never for one rolled back.
 */
data class OrganizationClosed(
    val orgId: UUID,
)
