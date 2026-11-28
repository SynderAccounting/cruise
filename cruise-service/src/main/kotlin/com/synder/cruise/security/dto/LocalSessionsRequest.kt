package com.synder.cruise.security.dto

/** Whether an organization's sessions may run on this server. */
data class LocalSessionsRequest(
    val enabled: Boolean? = null,
)
