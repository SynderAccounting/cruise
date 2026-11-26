package com.synder.cruise.security.dto

/** A project's Invitations tab: the invitations that give this project, newest first, and how many of them are open. */
data class ProjectInvitationsResponse(
    val invitations: List<ProjectInvitationItem>,
    val openCount: Long,
)
