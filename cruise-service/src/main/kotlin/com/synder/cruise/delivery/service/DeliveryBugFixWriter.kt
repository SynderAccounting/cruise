package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryBugFix
import com.synder.cruise.delivery.domain.DeliveryBugFixPr
import com.synder.cruise.delivery.repository.DeliveryBugFixPrRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixRepository
import java.util.UUID
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * Writes a change to a bug fix or one of its pull requests as the row is now, not as a copy loaded earlier remembered
 * it; the counterpart of [DeliveryTaskWriter].
 *
 * A `save()` of an earlier-loaded fix is a merge that writes every field of the stale copy back (a status the session's
 * end set, the log, a merge the monitor recorded). [update] and [updatePr] load the row in a short transaction of their
 * own and apply the change to that managed copy; both entities are `@DynamicUpdate`, so only changed fields are written.
 * The extra `save` is a Hibernate no-op that keeps the write visible wherever the change is read, tests included.
 *
 * For background code: do the slow work (git, GitHub, Jira) first, then apply the decision through the writer, and
 * never save a fix or pull request loaded before it. A fix's log is appended on the row by
 * [DeliveryBugFixRepository.appendLog]. New rows go through [create] and [createPr]; `DeliveryBugFixWriteGuardTest`
 * holds the rest of the application to that.
 */
@Component
class DeliveryBugFixWriter(
    private val fixes: DeliveryBugFixRepository,
    private val prs: DeliveryBugFixPrRepository,
    transactionManager: PlatformTransactionManager,
) {
    private val transaction = TransactionTemplate(transactionManager)

    /** Runs [change] on fix [id] as loaded now and returns its result; null, with nothing run, when the fix is gone. */
    fun <T> update(
        id: UUID,
        change: (DeliveryBugFix) -> T,
    ): T? =
        transaction.execute {
            fixes.findById(id).orElse(null)?.let { fix -> change(fix).also { fixes.save(fix) } }
        }

    /** [update] for fix pull request [id]. */
    fun <T> updatePr(
        id: UUID,
        change: (DeliveryBugFixPr) -> T,
    ): T? =
        transaction.execute {
            prs.findById(id).orElse(null)?.let { pr -> change(pr).also { prs.save(pr) } }
        }

    /** Stores a new [fix] and returns the same instance, its id set by the insert. */
    fun create(fix: DeliveryBugFix): DeliveryBugFix {
        transaction.executeWithoutResult {
            require(fix.id == null) { "the fix of ${fix.bugKey} is stored already: a change to it goes through update" }
            fixes.save(fix)
        }
        return fix
    }

    /** Stores a new fix pull request and returns the same instance, its id set by the insert. */
    fun createPr(pr: DeliveryBugFixPr): DeliveryBugFixPr {
        transaction.executeWithoutResult {
            require(pr.id == null) { "${pr.prUrl ?: pr.fixBranch} is stored already: a change to it goes through updatePr" }
            prs.save(pr)
        }
        return pr
    }
}
