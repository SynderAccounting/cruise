package com.synder.cruise.security.dto

/** An account deleted: whether an organization of its closed with it, and what letting it go did in each. */
data class AdminAccountDeleted(
    val deleted: Boolean,
    val organizationClosed: Boolean,
    val consequences: String,
)
