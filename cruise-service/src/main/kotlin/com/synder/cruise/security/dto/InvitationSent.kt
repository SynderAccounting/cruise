package com.synder.cruise.security.dto

/**
 * What creating, resending or renewing an invitation answers: the invitation, its new [link] — shown once, to be copied —
 * and whether its email was handed to delivery. The link opens the invitation, so it is left out of [toString]: no log or
 * audit row that prints this answer carries it.
 */
data class InvitationSent(
    val invitation: InvitationListItem,
    val link: String,
    val emailSent: Boolean,
) {
    override fun toString(): String = "InvitationSent(invitation=${invitation.id}, email=${invitation.email}, emailSent=$emailSent)"
}
