package com.synder.cruise.security.jwt

import java.util.UUID

/** A refresh token's row ([com.synder.cruise.security.service.RefreshSessionsService]): its own [id] and its sign-in's [session]. */
data class RefreshGrant(
    val id: UUID,
    val session: UUID,
)
