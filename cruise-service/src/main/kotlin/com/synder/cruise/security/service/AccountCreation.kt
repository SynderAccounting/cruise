package com.synder.cruise.security.service

import org.hibernate.exception.ConstraintViolationException
import org.springframework.dao.DataIntegrityViolationException

/**
 * How an address someone typed is read — on the sign-up form, an invitation, a password reset — trimmed and in lower case
 * ([normalized]); and how a save that meets an account of the same address, made at the same moment, is told from any
 * other broken constraint ([isAddressTaken]).
 *
 * A manager does not make accounts straight into their organization: people join through invitations.
 */
object AccountCreation {
    /** The unique constraints an account's address meets: as stored, and in any case. */
    private val EMAIL_CONSTRAINTS = setOf("users_email_key", "uq_users_email_lower")

    /** [email] as an account is made with it: trimmed and in lower case. */
    fun normalized(email: String): String = email.trim().lowercase()

    /** Whether [e] is a save meeting an account of the same address — as stored, or in any case — made at the same moment. */
    fun isAddressTaken(e: DataIntegrityViolationException): Boolean =
        generateSequence<Throwable>(e) { it.cause }
            .filterIsInstance<ConstraintViolationException>()
            .firstOrNull()
            ?.constraintName in EMAIL_CONSTRAINTS
}
