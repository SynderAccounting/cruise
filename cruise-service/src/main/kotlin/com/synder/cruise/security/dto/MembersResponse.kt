package com.synder.cruise.security.dto

/** The Members page: the organization's live projects, oldest first, and its people with their access to each. */
data class MembersResponse(
    val projects: List<OrgProjectResponse>,
    val members: List<MemberResponse>,
)
