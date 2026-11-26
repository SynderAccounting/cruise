package com.synder.cruise.delivery.repository

import com.synder.cruise.delivery.domain.DeliveryBugFixPr
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository

interface DeliveryBugFixPrRepository : JpaRepository<DeliveryBugFixPr, UUID> {
    fun findByReviewMonitorActiveTrue(): List<DeliveryBugFixPr>

    fun findByBugFixId(bugFixId: UUID): List<DeliveryBugFixPr>

    /** The fix pull requests still open — neither merged nor closed. */
    fun findByMergedFalseAndClosedFalse(): List<DeliveryBugFixPr>
}
