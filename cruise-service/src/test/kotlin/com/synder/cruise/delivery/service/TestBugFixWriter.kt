package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.repository.DeliveryBugFixPrRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixRepository
import org.springframework.transaction.PlatformTransactionManager

/**
 * A real [DeliveryBugFixWriter] over [fixes] and [prs] (usually the test's own mocked repositories), with [transactions]
 * standing in for the database's — [taskWriter]'s counterpart for bug fixes.
 *
 * The change runs on whatever `findById` answers: the same instance the code under test loaded makes the two one row, a
 * different one stands for the row as it is by the time the change is applied. A row a test never answered for is gone,
 * and the change does not run.
 */
internal fun bugFixWriter(
    fixes: DeliveryBugFixRepository,
    prs: DeliveryBugFixPrRepository,
    transactions: PlatformTransactionManager = RecordedTransactions(),
): DeliveryBugFixWriter = DeliveryBugFixWriter(fixes, prs, transactions)
