package com.synder.cruise.security.dto

import com.fasterxml.jackson.annotation.JsonInclude

/** A coded refusal of an invitation endpoint: `{message, code}`, and the open invitation's id for INVITATION_EXISTS. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class InvitationRefusalResponse(
    val message: String,
    val code: String,
    val invitationId: String? = null,
)
