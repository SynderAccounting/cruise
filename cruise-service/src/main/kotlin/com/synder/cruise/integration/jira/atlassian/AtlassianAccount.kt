package com.synder.cruise.integration.jira.atlassian

/** Atlassian's word on the account a token belongs to. */
data class AtlassianAccount(
    val accountId: String,
    val name: String?,
    val email: String?,
)
