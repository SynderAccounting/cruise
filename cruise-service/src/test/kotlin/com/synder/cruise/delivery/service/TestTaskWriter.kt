package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import java.util.UUID
import org.mockito.ArgumentMatchers
import org.mockito.Mockito
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.support.SimpleTransactionStatus

/**
 * A real [DeliveryTaskWriter] over [tasks] (usually the test's own mocked repository), with [transactions] standing in for
 * the database's.
 *
 * Real, because a mock would not run the change at all. The change runs on whatever [DeliveryTaskRepository.findById]
 * answers, which is what a test controls: answer the same instance the code under test loaded to make the two one task,
 * or a different one to stand for the task as it is by the time the change is applied. The writer reads the task under
 * its row lock ([DeliveryTaskRepository.findByIdForUpdate]); a mocked [tasks] answers that read as it answers `findById`.
 */
internal fun taskWriter(
    tasks: DeliveryTaskRepository,
    transactions: PlatformTransactionManager = RecordedTransactions(),
): DeliveryTaskWriter {
    if (Mockito.mockingDetails(tasks).isMock) {
        Mockito
            .lenient()
            .doAnswer { tasks.findById(it.getArgument(0)).orElse(null) }
            .`when`(tasks)
            .findByIdForUpdate(ArgumentMatchers.any(UUID::class.java) ?: UUID(0, 0))
    }
    return DeliveryTaskWriter(tasks, transactions)
}

/**
 * A transaction manager with no database behind it, which keeps a record instead: `begin`, then `commit` or `rollback`,
 * in order. Enough to say that something was written in a transaction of its own, and before what. A [commitFailure]
 * is what the database answers every commit with — a constraint the write broke, say — recorded as `commit failed`.
 */
internal class RecordedTransactions : PlatformTransactionManager {
    val events = mutableListOf<String>()

    var commitFailure: RuntimeException? = null

    override fun getTransaction(definition: TransactionDefinition?): TransactionStatus {
        events += "begin"
        return SimpleTransactionStatus()
    }

    override fun commit(status: TransactionStatus) {
        commitFailure?.let {
            events += "commit failed"
            throw it
        }
        events += "commit"
    }

    override fun rollback(status: TransactionStatus) {
        events += "rollback"
    }
}
