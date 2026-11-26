package com.synder.cruise.security.domain

import java.time.Duration

/** What a mailed link does, and how long it may be used: the portal's own rule, not an external service's. */
enum class EmailTokenPurpose(
    val lifetime: Duration,
) {
    /** Confirms the address an account was made with ("Confirm your email for Cruise"). */
    VERIFY_EMAIL(Duration.ofHours(24)),

    /** Sets a new password ("Reset your Cruise password"). */
    RESET_PASSWORD(Duration.ofHours(1)),
}
