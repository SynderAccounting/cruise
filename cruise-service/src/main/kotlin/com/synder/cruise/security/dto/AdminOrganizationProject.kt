package com.synder.cruise.security.dto

import java.time.Instant

/** One of its projects; an archived one can be deleted. */
data class AdminOrganizationProject(
    val id: String,
    val key: String,
    val name: String,
    val createdAt: Instant?,
    val createdBy: String?,
    val archivedAt: Instant?,
    val archivedBy: String?,
)
