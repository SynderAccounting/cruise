package com.synder.cruise.delivery.dto

data class ProjectMatch(
    val id: String,
    val key: String,
    val name: String,
    /** The project's organization: a key is unique within an organization only, so an address names both. */
    val organizationId: String,
    val organizationSlug: String,
    val organizationName: String,
)
