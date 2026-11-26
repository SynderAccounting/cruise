package com.synder.cruise.delivery.snapshot

import mu.KotlinLogging
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate

private val logger = KotlinLogging.logger {}

/**
 * A snapshot's reads and writes in a transaction of their own. Inside the caller's, a database error there — a lock
 * timeout, a lost connection, a constraint — would mark the whole transaction rollback-only, and the start, the claim or
 * the run around it would fail at its commit although the snapshot code caught the error; a snapshot never fails what asked
 * for it. In a transaction of its own, it rolls back alone.
 *
 * The same holds one level down: a failure must be caught OUTSIDE [now], never inside its block — a repository call that
 * throws has marked the transaction of its own rollback-only already, and a block that swallows the error and returns has
 * its commit fail instead.
 */
@Component
class OwnTransaction(
    transactions: PlatformTransactionManager,
) {
    private val template = TransactionTemplate(transactions).apply { propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW }

    /** [block] in a transaction of its own, now; what it throws reaches the caller, whose own transaction it leaves as it was. */
    fun <T> now(block: () -> T?): T? = template.execute { block() }

    /**
     * [block] once the caller's transaction has committed — never when it rolls back — or now when none is open. A write
     * from a commit callback is kept only in a transaction of its own: [block] opens one with [now]. What it throws is logged
     * as [what] and goes no further: after the commit it would reach a caller whose work is done.
     */
    fun afterCommit(
        what: String,
        block: () -> Unit,
    ) {
        val guarded = {
            try {
                block()
            } catch (e: Exception) {
                logger.warn { "$what: ${e.message}" }
            }
        }
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            guarded()
            return
        }
        TransactionSynchronizationManager.registerSynchronization(
            object : TransactionSynchronization {
                override fun afterCommit() = guarded()
            },
        )
    }
}
