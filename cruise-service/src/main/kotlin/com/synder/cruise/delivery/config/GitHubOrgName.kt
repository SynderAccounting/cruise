package com.synder.cruise.delivery.config

/**
 * The GitHub organization the open project's repositories live in — `delivery.github-org`, an organization's setting
 * (Organization settings → Connections → GitHub), which a project may override. The one place it is read.
 *
 * It has no fallback: a missing row and one saved blank are the same — not set — and work that needs it stops with
 * [NOT_SET] instead of reading another organization's repositories. In a request that is a 409 ([IllegalStateException],
 * `ErrorHandlingControllerAdvice`); in a background pass, one WARN for the project (`Tenancy.forEachActiveProject`).
 */
object GitHubOrgName {
    /** What work that needs the GitHub organization says while it is not set. */
    const val NOT_SET = "Set the GitHub organization in Organization settings → Connections → GitHub"

    /** The GitHub organization the work running now uses; null when it is not set — no row, or one saved blank. */
    fun of(settings: DeliverySettingsResolver): String? {
        // Typed nullable on purpose: a mocked resolver answers null for a read nobody stubbed.
        val value: String? = settings.getString(DeliverySettingKeys.GITHUB_ORG, "")
        return value?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** The GitHub organization the work running now uses; throws [IllegalStateException] with [NOT_SET] while it is not set. */
    fun require(settings: DeliverySettingsResolver): String = of(settings) ?: throw IllegalStateException(NOT_SET)
}
