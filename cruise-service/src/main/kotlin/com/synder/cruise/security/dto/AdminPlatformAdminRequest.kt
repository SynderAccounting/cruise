package com.synder.cruise.security.dto

/** Makes an account a platform ADMIN — [confirm] its email — or takes the role away. */
data class AdminPlatformAdminRequest(
    val admin: Boolean? = null,
    val confirm: String? = null,
)
