package com.synder.cruise.security.dto

/** What an accepted invitation answers: the organization joined, where to go, and the archived projects skipped. */
data class AcceptResponse(
    val organization: AcceptedOrganization,
    /**
     * Where the UI goes next: the first live project the invitation gives, under the organization's address
     * (`/o/{slug}/p/{key}`), else the organization itself (`/o/{slug}`), whose start page the UI picks.
     */
    val redirectTo: String,
    val skippedProjects: List<String>,
)
