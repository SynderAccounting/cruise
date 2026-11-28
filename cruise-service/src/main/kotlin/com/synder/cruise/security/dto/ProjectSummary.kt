package com.synder.cruise.security.dto

data class ProjectSummary(
    val id: String,
    val key: String,
    val name: String,
    val roles: List<String>,
    /** Whether the project has QA: its organization has it, and it was not switched off for the project. */
    val qa: Boolean = false,
)
