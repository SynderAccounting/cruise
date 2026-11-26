package com.synder.cruise.security.service

import java.util.UUID
import org.springframework.http.HttpStatus

/**
 * Why an invitation endpoint refused, with the reason's [code] for the pages and a sentence they show as it
 * is; [invitationId] names the open invitation an INVITATION_EXISTS refusal met, so the manager can resend it. Answered in
 * the coded refusal shape, `{message, code}` (+ `invitationId`), by the invitation controllers.
 */
class InvitationRefusal(
    val status: HttpStatus,
    val code: String,
    override val message: String,
    val invitationId: UUID? = null,
) : RuntimeException(message) {
    companion object {
        const val ALREADY_A_MEMBER = "ALREADY_A_MEMBER"
        const val INVITATION_EXISTS = "INVITATION_EXISTS"
        const val TOO_MANY_OPEN = "TOO_MANY_OPEN"
        const val INVITATION_CLOSED = "INVITATION_CLOSED"
        const val INVITATION_INVALID = "INVITATION_INVALID"
        const val INVITATION_EXPIRED = "INVITATION_EXPIRED"
        const val EMAIL_NOT_VERIFIED = "EMAIL_NOT_VERIFIED"
        const val WRONG_ACCOUNT = "WRONG_ACCOUNT"
        const val ORG_NOT_ACTIVE = "ORG_NOT_ACTIVE"

        fun alreadyAMember(
            email: String,
            organization: String,
        ) = InvitationRefusal(HttpStatus.CONFLICT, ALREADY_A_MEMBER, "$email is already a member of $organization")

        fun invitationExists(
            email: String,
            id: UUID,
        ) = InvitationRefusal(HttpStatus.CONFLICT, INVITATION_EXISTS, "$email already has an open invitation", id)

        fun tooManyOpen(
            organization: String,
            open: Long,
            cap: Int,
        ) = InvitationRefusal(
            HttpStatus.CONFLICT,
            TOO_MANY_OPEN,
            if (cap == 0) {
                "Invitations are stopped on this Cruise right now"
            } else {
                "$organization has $open open invitation${if (open == 1L) "" else "s"} — revoke some first"
            },
        )

        /** A manager's revoke of one that ended already: accepted, declined or revoked. */
        fun closedForManager() = InvitationRefusal(HttpStatus.CONFLICT, INVITATION_CLOSED, "This invitation is no longer open")

        /** The addressee's accept or decline of one that ended: accepted by someone else, declined or revoked. */
        fun closed() = InvitationRefusal(HttpStatus.GONE, INVITATION_CLOSED, "This invitation is no longer open")

        fun invalid() = InvitationRefusal(HttpStatus.NOT_FOUND, INVITATION_INVALID, "This invitation link isn't valid")

        fun expired() = InvitationRefusal(HttpStatus.GONE, INVITATION_EXPIRED, "This invitation has expired")

        fun emailNotVerified() = InvitationRefusal(HttpStatus.FORBIDDEN, EMAIL_NOT_VERIFIED, "Confirm your email first")

        fun wrongAccount(
            invited: String,
            signedIn: String,
        ) = InvitationRefusal(HttpStatus.FORBIDDEN, WRONG_ACCOUNT, "This invitation is for $invited. You're signed in as $signedIn.")

        fun organizationNotActive(organization: String) =
            InvitationRefusal(HttpStatus.CONFLICT, ORG_NOT_ACTIVE, "$organization can't take new members right now.")
    }
}
