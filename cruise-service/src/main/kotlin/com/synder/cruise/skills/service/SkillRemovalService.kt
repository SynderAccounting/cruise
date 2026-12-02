package com.synder.cruise.skills.service

import com.synder.cruise.security.Caller
import com.synder.cruise.skills.domain.SkillCollection
import com.synder.cruise.skills.repository.SkillCollectionRepository
import java.util.UUID
import mu.KotlinLogging
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

private val logger = KotlinLogging.logger {}

/**
 * A collection of an organization's skills removed: its rows go at once — every phase's use of its skills with them — so
 * no new session gets it. Its files go as the organization's lock is let go ([SkillLibraryLock], [RevisionJanitor]): at
 * once when no live run uses the collection, else once the last run that does has ended — its link and the revision that
 * run started with stay for it until then.
 */
@Service
class SkillRemovalService(
    private val collections: SkillCollectionRepository,
    private val lock: SkillLibraryLock,
    transactionManager: PlatformTransactionManager,
) {
    private val transaction = TransactionTemplate(transactionManager)

    /** Removes collection [id] of [orgId]: its rows now, its files once no live run uses them. Answers the collection as it was. */
    fun remove(
        orgId: UUID,
        id: UUID,
    ): SkillCollection {
        Caller.refuseDemo()
        return lock.locked(orgId) {
            val collection = collections.findByIdAndOrgId(id, orgId) ?: throw SkillRefusal.notFound(id)
            transaction.executeWithoutResult { collections.deleteById(id) }
            logger.info { "Removed collection ${collection.name} ($id) of organization $orgId" }
            collection
        }
    }
}
