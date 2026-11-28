package com.synder.cruise.delivery.domain

import com.synder.cruise.shared.jpa.ProjectScopedEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.time.Instant

/**
 * Durable per-repo metadata (one row per repo name in its project). The repo *list* still comes from the
 * TARGET_REPOS setting and on-disk PRESENT/MISSING state is still checked live; this holds only
 * facts that aren't derivable from disk: clone + last-fetch time/status/error.
 */
@Entity
@Table(name = "delivery_repos")
class DeliveryRepo(
    @Column(nullable = false, length = 100)
    val name: String,
    @Column(name = "cloned_at")
    var clonedAt: Instant? = null,
    @Column(name = "last_fetched_at")
    var lastFetchedAt: Instant? = null,
    @Enumerated(EnumType.STRING)
    @Column(name = "last_fetch_status", length = 20)
    var lastFetchStatus: RepoRefreshStatus? = null,
    @Column(name = "last_fetch_error", columnDefinition = "text")
    var lastFetchError: String? = null,
    @Column(name = "last_refreshed_by", length = 200)
    var lastRefreshedBy: String? = null,
) : ProjectScopedEntity()
