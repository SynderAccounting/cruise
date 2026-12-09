package com.synder.cruise.security.dto

/** What closing the organization did: its [name], how many [members] went from it and how many of its projects were [archived]. */
data class ClosedOrganizationResponse(
    val name: String,
    val members: Int,
    val archived: Int,
)
