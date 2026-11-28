package com.synder.cruise.security.dto

import java.time.Instant

/** One of its projects; [deletable]: archived, and not the one whose directory is the repositories' root (the root project). */
data class AdminOrganizationProject(
    val id: String,
    val key: String,
    val name: String,
    val createdAt: Instant?,
    val createdBy: String?,
    val archivedAt: Instant?,
    val archivedBy: String?,
    val deletable: Boolean,
)
