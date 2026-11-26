package com.synder.cruise.security.dto

import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

/** An address typed into a form that mails a link: resend the confirmation, forgot the password. */
data class EmailRequest(
    @field:NotBlank(message = "Enter your email address")
    @field:Email(message = "Enter a valid email address")
    @field:Size(max = 255, message = "An address of 255 characters at most")
    val email: String,
)
