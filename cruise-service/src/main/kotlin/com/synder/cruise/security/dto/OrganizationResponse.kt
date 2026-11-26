package com.synder.cruise.security.dto

/** The caller's organization, and what its pages offer yet. */
data class OrganizationResponse(
    val id: String,
    val slug: String,
    val name: String,
    val website: String?,
    val status: String,
    /** Whether its sessions may run on this server — a platform admin's switch, read-only here. */
    val localSessions: Boolean,
    val capabilities: OrganizationCapabilities,
)
