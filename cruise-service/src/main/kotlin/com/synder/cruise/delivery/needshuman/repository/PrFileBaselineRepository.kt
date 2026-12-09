package com.synder.cruise.delivery.needshuman.repository

import com.synder.cruise.delivery.needshuman.domain.PrFileBaseline
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository

interface PrFileBaselineRepository : JpaRepository<PrFileBaseline, UUID> {
    /** The latest baseline of [repo]'s pull request [prNumber] of [taskId], its files not read. */
    fun findFirstByTaskIdAndRepoAndPrNumberOrderByCreatedAtDesc(
        taskId: UUID,
        repo: String,
        prNumber: Int,
    ): PrFileBaselineSummary?
}
