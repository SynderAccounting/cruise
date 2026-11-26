package com.synder.cruise.delivery.github.webhook.domain

import com.synder.cruise.delivery.github.webhook.GitHubAppConnect
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * An installation of the GitHub App connected to a Cruise organization: the app's webhook takes
 * the installation's deliveries to that organization's projects alone. Connected by a manager whose GitHub user token
 * reaches the installation ([GitHubAppConnect]); one organization at most. No tenant filters the table: each reader names
 * the organization or the installation it asks about.
 */
@Entity
@Table(name = "github_app_installations")
class GitHubAppInstallation(
    @Column(name = "installation_id", nullable = false, updatable = false)
    val installationId: Long,
    @Column(name = "org_id", nullable = false, updatable = false)
    val orgId: UUID,
    /** What GitHub calls the account the app is installed on — shown, never trusted. */
    @Column(name = "account_login", nullable = false, length = 100)
    var accountLogin: String,
    /** `Organization` or `User`, as GitHub says it. */
    @Column(name = "account_type", length = 20)
    var accountType: String? = null,
    @Column(name = "connected_by")
    var connectedBy: String? = null,
    @Column(name = "connected_at", nullable = false)
    var connectedAt: Instant = Instant.now(),
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(updatable = false, nullable = false)
    val id: UUID? = null,
)
