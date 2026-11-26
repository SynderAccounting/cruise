package com.synder.cruise.security.dto

data class OrgProjectResponse(
    val id: String,
    val key: String,
    val name: String,
    /** Whether the project follows its organization's QA: false once QA was switched off for it, and the QA role means nothing in it. */
    val qa: Boolean = true,
)
