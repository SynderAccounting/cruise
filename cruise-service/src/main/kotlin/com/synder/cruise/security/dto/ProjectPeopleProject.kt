package com.synder.cruise.security.dto

/** The project the page is of — the request's, never one the client names. */
data class ProjectPeopleProject(
    val id: String,
    val key: String,
    val name: String,
    /** Whether the project has QA: its organization has it, and it was not switched off for the project. QA is given only then. */
    val qa: Boolean,
)
