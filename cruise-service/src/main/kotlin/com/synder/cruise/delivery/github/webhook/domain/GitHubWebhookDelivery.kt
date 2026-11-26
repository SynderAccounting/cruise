package com.synder.cruise.delivery.github.webhook.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * A delivery of the GitHub App's webhook the portal took (a table), by GitHub's own id, so a redelivery
 * is taken once. The platform's: of no organization or project — [installationId] says whose it is ([GitHubAppInstallation]),
 * [projects] how many projects it set going.
 */
@Entity
@Table(name = "github_webhook_deliveries")
class GitHubWebhookDelivery(
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(updatable = false, nullable = false)
    val id: UUID? = null,
    @Column(name = "delivery_id", nullable = false, length = 100)
    val deliveryId: String,
    @Column(nullable = false, length = 50)
    val event: String,
    @Column(length = 50)
    val action: String? = null,
    /** The installation of the app it came from; null for a delivery of none (the app's own `ping`). */
    @Column(name = "installation_id")
    val installationId: Long? = null,
    /** `owner/name`, lower case; null for an event about no repository (`ping` of an app, an installation). */
    @Column(length = 200)
    val repository: String? = null,
    @Column(nullable = false)
    val projects: Int = 0,
    @Column(name = "received_at", nullable = false)
    val receivedAt: Instant = Instant.now(),
)
