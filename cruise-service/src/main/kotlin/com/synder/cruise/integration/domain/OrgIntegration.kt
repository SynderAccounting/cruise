package com.synder.cruise.integration.domain

import com.synder.cruise.integration.Integration
import com.synder.cruise.integration.IntegrationAvailability
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * A restricted integration a platform ADMIN enabled for one organization: its row says the organization may use
 * it, who enabled it and when; no row, it may not ([IntegrationAvailability]). Disabling deletes the row — the platform's
 * audit keeps who did. An organization's deletion takes its rows with it; an account's leaves the row with no one named.
 * No tenant filters the table: the platform's administration names the organization, and a reader asks for its own.
 */
@Entity
@Table(name = "org_integrations")
class OrgIntegration(
    @Column(name = "org_id", nullable = false, updatable = false)
    val orgId: UUID,
    /** The integration's name, as [Integration] spells it. */
    @Column(nullable = false, updatable = false, length = 40)
    val integration: String,
    @Column(name = "enabled_by", updatable = false)
    val enabledBy: UUID? = null,
    @Column(name = "enabled_at", nullable = false, updatable = false)
    val enabledAt: Instant = Instant.now(),
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(updatable = false, nullable = false)
    val id: UUID? = null,
)
