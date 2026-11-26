package com.synder.cruise.security.dto

/** Its projects' agents, archived projects' included, by status. */
data class AdminAgentCounts(
    val active: Int,
    val disabled: Int,
)
