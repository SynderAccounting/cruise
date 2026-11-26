package com.synder.cruise.security.dto

/**
 * One connection: set on the organization's level ([organization]: a non-empty row of every key it needs), and in how many
 * of its live projects a row of its own sets it ([projects]: every key set, one at least by the project's own row).
 */
data class AdminConnection(
    val organization: Boolean,
    val projects: Int,
)
