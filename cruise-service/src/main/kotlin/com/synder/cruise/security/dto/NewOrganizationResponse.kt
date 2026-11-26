package com.synder.cruise.security.dto

/**
 * The organization the wizard made, as `/api/auth/me` describes one ([OrganizationResponse]), with its slug: its pages live
 * under it (`/o/{slug}/…`), where the wizard goes next. The slug is the creator's own organization's — `/api/auth/me`
 * lists it too — so a suffix it was given (`acme-ltd-2`) tells only them that another organization has the name.
 */
data class NewOrganizationResponse(
    val id: String,
    /** The name its addresses carry: the wizard opens `/o/{slug}/get-started`. */
    val slug: String,
    val name: String,
    val website: String?,
    val status: String,
    val localSessions: Boolean,
    val capabilities: OrganizationCapabilities,
)
