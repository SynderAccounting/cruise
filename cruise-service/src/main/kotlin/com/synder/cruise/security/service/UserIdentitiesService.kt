package com.synder.cruise.security.service

import com.synder.cruise.security.domain.SignInProvider
import com.synder.cruise.security.domain.UserIdentity
import com.synder.cruise.security.repository.UserIdentityRepository
import java.time.Instant
import java.util.UUID
import mu.KotlinLogging
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

private val logger = KotlinLogging.logger {}

/**
 * The services' accounts linked to Cruise accounts. A service account belongs to one Cruise account at
 * most; a Cruise account links one account of each service — linking another replaces it, as the person asked. Every
 * call is its own short transaction: a link that meets a link made at the same moment is told by the unique constraint,
 * not by a lock, and a replacement that loses that race leaves the account's old link where it was.
 */
@Service
class UserIdentitiesService(
    private val identities: UserIdentityRepository,
    transactionManager: PlatformTransactionManager,
) {
    private val transaction = TransactionTemplate(transactionManager)

    /** The link of [provider]'s account [subject]; null when no Cruise account has it. */
    fun find(
        provider: SignInProvider,
        subject: String,
    ): UserIdentity? = identities.findByProviderAndSubject(provider, subject)

    fun of(userId: UUID): List<UserIdentity> = identities.findByUserId(userId)

    /** The services each of [userIds] can sign in with, for a page of people. */
    fun providersOf(userIds: Collection<UUID>): Map<UUID, Set<SignInProvider>> =
        if (userIds.isEmpty()) {
            emptyMap()
        } else {
            identities.findByUserIdIn(userIds).groupBy({ it.userId }, { it.provider }).mapValues { it.value.toSet() }
        }

    /** A sign-in through [identity] just happened: when, and what the service calls the person now. */
    fun used(
        identity: UserIdentity,
        name: String?,
    ) {
        identity.lastUsedAt = Instant.now()
        if (name != null) identity.name = name
        identities.save(identity)
    }

    /**
     * Links [provider]'s account [subject] to account [userId]: [Linked.AS_BEFORE] when it was linked to it already,
     * [Linked.NEW] when it is now — any other account of [provider] the account had is replaced — and [Linked.TAKEN] when
     * another Cruise account has it.
     */
    fun link(
        userId: UUID,
        provider: SignInProvider,
        subject: String,
        name: String?,
    ): Linked {
        val now = Instant.now()
        identities.findByProviderAndSubject(provider, subject)?.let { existing ->
            if (existing.userId != userId) return Linked.TAKEN
            used(existing, name)
            return Linked.AS_BEFORE
        }
        return try {
            transaction.executeWithoutResult {
                identities.findByUserIdAndProvider(userId, provider)?.let(identities::delete)
                identities.flush()
                identities.saveAndFlush(
                    UserIdentity(userId = userId, provider = provider, subject = subject, name = name, linkedAt = now, lastUsedAt = now),
                )
            }
            Linked.NEW
        } catch (e: DataIntegrityViolationException) {
            logger.info { "Linking $provider account $subject to $userId met a link made at the same moment: ${e.mostSpecificCause.message}" }
            if (identities.findByProviderAndSubject(provider, subject)?.userId == userId) Linked.AS_BEFORE else Linked.TAKEN
        }
    }

    /** The Google account ([subject][UserIdentity.subject]) account [userId] signs in with, once it has; null before its first. */
    fun googleSubjectOf(userId: UUID): String? = identities.findByUserIdAndProvider(userId, SignInProvider.GOOGLE)?.subject

    /**
     * Records a Google sign-in of account [userId] as Google's account [subject]: the Google account it signs in with from now
     * on ([googleSubjectOf]). A Google account that signs in to another account already keeps that one: moving the row would
     * unbind the other account, and the next Google account given its address would open it. Never fails the sign-in: a row
     * that cannot be written is logged and left.
     */
    fun recordGoogle(
        userId: UUID,
        subject: String,
        email: String,
    ) {
        try {
            val now = Instant.now()
            val bySubject = identities.findByProviderAndSubject(SignInProvider.GOOGLE, subject)
            if (bySubject != null && bySubject.userId != userId) {
                logger.info { "The Google account that signed in as $email signs in to another account already: that one stays bound to it" }
                return
            }
            val row =
                identities.findByUserIdAndProvider(userId, SignInProvider.GOOGLE)
                    ?: UserIdentity(userId = userId, provider = SignInProvider.GOOGLE, subject = subject, linkedAt = now)
            row.subject = subject
            row.name = email
            row.lastUsedAt = now
            identities.saveAndFlush(row)
        } catch (e: Exception) {
            logger.warn(e) { "Could not record the Google sign-in of $email" }
        }
    }

    /**
     * Removes every GitHub and Atlassian link of account [userId]: its address was just taken over by its owner (the
     * pre-hijack rule), and whoever held the account before them may have linked their own service accounts to it.
     * Google's row stays: it signs in by the address, which is the owner's now.
     */
    fun dropServiceLinks(userId: UUID) {
        val dropped = identities.deleteLinks(userId, SERVICES)
        if (dropped > 0) logger.warn { "Dropped $dropped service sign-in links of account $userId: its address was taken over by its owner" }
    }

    /** Removes account [userId]'s link to [provider]; false when it had none. */
    fun unlink(
        userId: UUID,
        provider: SignInProvider,
    ): Boolean {
        val identity = identities.findByUserIdAndProvider(userId, provider) ?: return false
        identities.delete(identity)
        return true
    }

    private companion object {
        /** The services a person links by hand, as against Google, which signs in by the address. */
        val SERVICES = listOf(SignInProvider.GITHUB, SignInProvider.ATLASSIAN)
    }

    enum class Linked {
        NEW,
        AS_BEFORE,
        TAKEN,
    }
}
