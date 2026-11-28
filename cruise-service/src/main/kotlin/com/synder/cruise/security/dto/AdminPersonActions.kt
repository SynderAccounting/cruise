package com.synder.cruise.security.dto

/** What the caller may do to an account now. */
data class AdminPersonActions(
    val disable: Boolean,
    val enable: Boolean,
    val makeAdmin: Boolean,
    val removeAdmin: Boolean,
    val makeDemo: Boolean,
    val removeDemo: Boolean,
    val delete: Boolean,
)
