package com.synder.cruise.security.service

import com.synder.cruise.security.repository.UserRepository
import mu.KotlinLogging
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate

private val logger = KotlinLogging.logger {}

/**
 * "Last active" on the platform admin panel's People page: an account is stamped seen where its tokens are
 * issued — a password sign-in, Google's, the CLI's code, a refresh — at most hourly ([UserRepository.stampLastSeen]). In a
 * transaction of its own, so a failure here leaves the caller's alone; logged, never failing the sign-in. It never waits for
 * the account's row: a sign-in running inside a transaction that holds it — its own caller's — would otherwise wait for
 * itself. Metadata on the account: no tenant needed.
 */
@Component
class LastSeen(
    private val users: UserRepository,
    transactionManager: PlatformTransactionManager,
) {
    private val transaction =
        TransactionTemplate(transactionManager).apply { propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW }

    /** Stamps the account whose stored address is [email] as seen now, unless it was within the hour. */
    fun stamp(email: String) {
        try {
            transaction.executeWithoutResult { users.stampLastSeen(email) }
        } catch (e: Exception) {
            logger.warn(e) { "Could not stamp $email as seen: ${e.message}" }
        }
    }
}
