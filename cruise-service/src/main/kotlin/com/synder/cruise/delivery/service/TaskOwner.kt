package com.synder.cruise.delivery.service

/** Who "mine" is. The portal knows an email; Jira reports a display name — both are tried. */
data class TaskOwner(
    val email: String?,
    val displayName: String?,
)
