package com.synder.cruise.security.dto

import java.time.Instant

/**
 * One integration the platform may restrict, on an organization's admin page ([com.synder.cruise.integration.Integration]):
 * whether the platform restricts it now, whether the organization is allowed it should it be restricted ([enabled]: its own
 * switch, which may be set before the platform restricts it) — with who allowed it, by address, and when (null for the
 * migration's own, or once their account is gone) — and so whether it may use it now ([available]: not restricted, or
 * allowed).
 */
data class AdminOrganizationIntegration(
    /** Its name: `DATA_API`. */
    val id: String,
    val title: String,
    val restricted: Boolean,
    val enabled: Boolean,
    val available: Boolean,
    val enabledBy: String?,
    val enabledAt: Instant?,
)
