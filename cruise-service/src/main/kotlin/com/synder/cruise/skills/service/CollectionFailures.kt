package com.synder.cruise.skills.service

import com.synder.cruise.skills.repository.SkillCollectionRepository
import java.util.UUID
import mu.KotlinLogging
import org.springframework.core.NestedRuntimeException
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

private val logger = KotlinLogging.logger {}

/**
 * Why the last update of a collection failed: kept on the collection until an update works — its update date stays that of
 * the last one that did — and said in the update's refusal. Logged when it cannot be kept: the refusal says why all the same.
 */
@Component
class CollectionFailures(
    private val collections: SkillCollectionRepository,
    transactionManager: PlatformTransactionManager,
) {
    private val transaction = TransactionTemplate(transactionManager)

    /** The refusal of collection [id]'s update for [reason], which is kept on the collection as why its last update failed. */
    fun updateFailed(
        id: UUID,
        reason: String,
        cause: Exception? = null,
    ): SkillRefusal {
        record(id, reason)
        return SkillRefusal.updateFailed(reason).apply { cause?.let(::initCause) }
    }

    private fun record(
        id: UUID,
        reason: String,
    ) {
        try {
            transaction.executeWithoutResult { collections.findById(id).ifPresent { it.error = reason } }
        } catch (e: NestedRuntimeException) {
            logger.warn { "Could not keep why collection $id failed to update: ${e.message}" }
        }
    }
}
