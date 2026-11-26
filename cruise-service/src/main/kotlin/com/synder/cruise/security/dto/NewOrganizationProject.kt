package com.synder.cruise.security.dto

/** The first project of a new organization: its name, and its key — its address, `/p/{key}`. */
data class NewOrganizationProject(
    val name: String? = null,
    val key: String? = null,
)
