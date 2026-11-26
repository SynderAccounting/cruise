package com.synder.cruise.security.dto

/** The Invitations tab: the invitations listed, newest first, and how many are open — the tab's N. */
data class InvitationsResponse(
    val invitations: List<InvitationListItem>,
    val openCount: Long,
)
