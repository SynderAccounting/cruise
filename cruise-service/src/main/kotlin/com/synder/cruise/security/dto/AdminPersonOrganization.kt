package com.synder.cruise.security.dto

/** An organization an account belongs to, its status, and whether the account manages it. */
data class AdminPersonOrganization(
    val id: String,
    val name: String,
    val status: String,
    val manager: Boolean,
)
