package com.synder.cruise.security.dto

/** Whether the setup page may make the first administrator now: the portal holds no account, and its start wrote a code. */
data class FirstAdminStatusResponse(
    val needed: Boolean,
)
