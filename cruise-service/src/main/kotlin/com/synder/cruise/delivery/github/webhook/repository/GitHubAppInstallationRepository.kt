package com.synder.cruise.delivery.github.webhook.repository

import com.synder.cruise.delivery.github.webhook.domain.GitHubAppInstallation
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.transaction.annotation.Transactional

interface GitHubAppInstallationRepository : JpaRepository<GitHubAppInstallation, UUID> {
    fun findByInstallationId(installationId: Long): GitHubAppInstallation?

    fun findByOrgIdOrderByConnectedAtAsc(orgId: UUID): List<GitHubAppInstallation>

    @Modifying
    @Transactional
    @Query("DELETE FROM GitHubAppInstallation i WHERE i.orgId = :orgId AND i.installationId = :installationId")
    fun deleteByOrgIdAndInstallationId(
        orgId: UUID,
        installationId: Long,
    ): Int

    @Modifying
    @Transactional
    @Query("DELETE FROM GitHubAppInstallation i WHERE i.installationId = :installationId")
    fun deleteByInstallationId(installationId: Long): Int
}
