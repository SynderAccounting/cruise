package com.synder.cruise.delivery.service

import java.util.UUID

/**
 * A session slot held for [key] before its session exists, counted with live sessions against
 * `delivery.max-concurrent-sessions` and the organization's own limit ([OrganizationSessionLimits]).
 * Releasing a reservation that a launch took over, or a later one replaced, does nothing.
 */
class SlotReservation internal constructor(
    val key: UUID,
    /** The organization whose slot it is; null for work of no organization. */
    val orgId: UUID? = null,
)
