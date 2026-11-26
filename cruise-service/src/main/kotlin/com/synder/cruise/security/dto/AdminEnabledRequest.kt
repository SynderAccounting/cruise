package com.synder.cruise.security.dto

/** Enables or disables an account. */
data class AdminEnabledRequest(
    val enabled: Boolean? = null,
)
