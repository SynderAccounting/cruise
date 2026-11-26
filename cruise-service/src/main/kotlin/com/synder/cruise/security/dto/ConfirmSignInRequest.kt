package com.synder.cruise.security.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

/** The mailed link of an Atlassian sign-in: its token, taken only with the cookie of the browser that asked. */
data class ConfirmSignInRequest(
    @field:NotBlank(message = "The link carries no token")
    @field:Size(max = 100, message = "The link's token is too long")
    val token: String,
)
