package com.synder.cruise.sources.render

data class TicketRepo(
    val repo: String,
    val branch: String,
    /** The project's base branch; null while it names none. */
    val baseBranch: String?,
)
