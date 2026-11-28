package com.synder.cruise.security.dto

/** One page of the People list, with the Organization filter's choices. */
data class AdminPeoplePage(
    val items: List<AdminPerson>,
    val total: Long,
    val page: Int,
    val size: Int,
    val organizations: List<AdminOrganizationChoice>,
)
