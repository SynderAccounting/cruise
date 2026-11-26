package com.synder.cruise.shared.dto

import java.time.Instant

data class SystemInfoResponse(
    /** When this JVM started — i.e. the moment of the last backend restart/deploy. */
    val startedAt: Instant,
    /** Module version baked into the jar at build time, null when build info is unavailable. */
    val version: String?,
    /** When the running jar was built — effectively the deploy identity, null when unavailable. */
    val builtAt: Instant?,
)
