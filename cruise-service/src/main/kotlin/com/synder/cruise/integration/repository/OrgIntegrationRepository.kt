package com.synder.cruise.integration.repository

import com.synder.cruise.integration.domain.OrgIntegration
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository

interface OrgIntegrationRepository : JpaRepository<OrgIntegration, UUID> {
    fun existsByOrgIdAndIntegration(
        orgId: UUID,
        integration: String,
    ): Boolean

    fun findByOrgId(orgId: UUID): List<OrgIntegration>

    fun findByOrgIdAndIntegration(
        orgId: UUID,
        integration: String,
    ): OrgIntegration?
}
