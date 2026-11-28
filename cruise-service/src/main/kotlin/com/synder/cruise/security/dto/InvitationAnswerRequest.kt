package com.synder.cruise.security.dto

import java.util.UUID

/** Accept or decline: by the link's [token], or by the invitation's [invitationId] from `/welcome` — exactly one. */
data class InvitationAnswerRequest(
    val token: String? = null,
    val invitationId: UUID? = null,
)
