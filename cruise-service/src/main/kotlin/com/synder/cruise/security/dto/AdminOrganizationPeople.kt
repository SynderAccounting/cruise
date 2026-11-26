package com.synder.cruise.security.dto

/** Its people counted: members, those whose account is disabled, its managers, and its invitations open now. */
data class AdminOrganizationPeople(
    val members: Int,
    val disabled: Int,
    val managers: List<AdminManager>,
    val invitationsPending: Int,
)
