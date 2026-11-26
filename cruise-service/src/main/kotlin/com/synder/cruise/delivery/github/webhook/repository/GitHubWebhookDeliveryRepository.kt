package com.synder.cruise.delivery.github.webhook.repository

import com.synder.cruise.delivery.github.webhook.domain.GitHubWebhookDelivery
import java.time.Instant
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.transaction.annotation.Transactional

interface GitHubWebhookDeliveryRepository : JpaRepository<GitHubWebhookDelivery, UUID> {
    fun existsByDeliveryId(deliveryId: String): Boolean

    /** The latest delivery of one of [installations] about one of [repositories] (`owner/name`, lower case). */
    fun findFirstByInstallationIdInAndRepositoryInOrderByReceivedAtDesc(
        installations: Collection<Long>,
        repositories: Collection<String>,
    ): GitHubWebhookDelivery?

    /** The latest delivery of one of [installations], of any kind: whether GitHub reaches the portal for them at all. */
    fun findFirstByInstallationIdInOrderByReceivedAtDesc(installations: Collection<Long>): GitHubWebhookDelivery?

    @Modifying
    @Transactional
    @Query("DELETE FROM GitHubWebhookDelivery d WHERE d.receivedAt < :before")
    fun deleteReceivedBefore(before: Instant): Int
}
