package com.synder.cruise.security.dto

data class OrganizationSummary(
    val id: String,
    val name: String,
    val status: String,
    /** Whether the person runs it. */
    val manager: Boolean,
    /** The name its addresses carry. */
    val slug: String,
)
