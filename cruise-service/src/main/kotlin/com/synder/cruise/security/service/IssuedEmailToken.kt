package com.synder.cruise.security.service

import java.time.Instant

/** A link's token as it was issued: [token] goes into the link and nowhere else — the database keeps its hash. */
data class IssuedEmailToken(
    val token: String,
    val expiresAt: Instant,
)
