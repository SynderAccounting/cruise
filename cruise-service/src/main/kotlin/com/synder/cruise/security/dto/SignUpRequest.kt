package com.synder.cruise.security.dto

import com.synder.cruise.shared.text.TextRules
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size

/**
 * The sign-up form: a name and an address, checked here field by field. No password: the link
 * mailed to the address sets it ([VerifyEmailRequest]), so only whoever reads the mailbox ever chooses one. A name with a
 * control character (Unicode Cc, NUL included) is refused here, before anything is looked up — the database would refuse
 * it for a new address only, and so tell a new address from a known one.
 */
data class SignUpRequest(
    @field:NotBlank(message = "Enter your name")
    @field:Size(max = 100, message = "A name of 100 characters at most")
    @field:Pattern(regexp = TextRules.NO_CONTROL_CHARACTERS, message = "Enter your name without control characters")
    val name: String,
    @field:NotBlank(message = "Enter your email address")
    @field:Email(message = "Enter a valid email address")
    @field:Size(max = 255, message = "An address of 255 characters at most")
    val email: String,
    /**
     * The token of the invitation the form was opened from: naming an open invitation of this very
     * address, it lets the account be made while sign-up is CLOSED. Anything else changes nothing — the answer is the same.
     * No longer than a link's token (43 characters: 32 bytes in base64url), so nothing larger is decoded.
     */
    @field:Size(max = INVITATION_TOKEN_LENGTH, message = "An invitation's token of $INVITATION_TOKEN_LENGTH characters at most")
    val invitationToken: String? = null,
)

/** The length of a link's token: 32 random bytes, base64url without padding (`EmailTokens.newToken`). */
const val INVITATION_TOKEN_LENGTH = 43
