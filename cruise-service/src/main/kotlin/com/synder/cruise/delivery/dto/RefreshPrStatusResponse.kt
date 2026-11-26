package com.synder.cruise.delivery.dto

/**
 * Result of POST /{id}/refresh-pr-status. Whatever could be read is already saved; [problems] names each read that
 * failed, so a refresh that changed nothing says why instead of looking like a pull request nobody has approved, or
 * one whose build is fine.
 */
data class RefreshPrStatusResponse(
    val task: DeliveryTaskResponse,
    val problems: List<String>,
)
