package com.synder.cruise.security.dto

data class InvitationProjectView(
    val projectId: String,
    val key: String,
    val name: String,
    val roles: List<String>,
)
