package com.synder.cruise.security.dto

/** A project an invitation gives, as its addressee sees it: no id. */
data class InvitationProjectSummary(
    val key: String,
    val name: String,
    val roles: List<String>,
)
