package com.synder.cruise.delivery.process

import java.time.Instant

/** What the deep check found, and where it ran. */
data class SandboxProbeReport(
    val checks: List<SandboxCheck>,
    /** The repositories' base it ran under: the portal's own setting. */
    val reposBase: String,
    val ranAt: Instant = Instant.now(),
)
