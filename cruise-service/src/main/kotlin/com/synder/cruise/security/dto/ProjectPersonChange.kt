package com.synder.cruise.security.dto

/** A change of one person's access to the request's project: with [access], exactly [roles]; without, it is taken away. */
data class ProjectPersonChange(
    val access: Boolean,
    val roles: List<String> = emptyList(),
)
