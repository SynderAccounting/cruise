package com.synder.cruise.delivery.config.jobs

import com.synder.cruise.delivery.service.DeliveryQaBugfixService
import com.synder.cruise.delivery.service.PrReviewMonitorService
import com.synder.cruise.tenancy.Tenancy
import mu.KotlinLogging
import org.quartz.DisallowConcurrentExecution
import org.quartz.Job
import org.quartz.JobExecutionContext
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Quartz job that checks active PR reviews (task PRs), the PR Info of the pull requests no longer watched, and QA
 * bug-fix PRs. Delegates to [PrReviewMonitorService.checkActiveReviews], [PrReviewMonitorService.refreshUnwatchedPrInfo]
 * and [DeliveryQaBugfixService.monitorFixPrs]. A slow run cannot overlap itself (see [DisallowConcurrentExecution]).
 * Runs once per live project of every active organization ([Tenancy.forEachActiveProject]).
 */
@Component
@DisallowConcurrentExecution
class ReviewMonitorJob(
    private val prReviewMonitorService: PrReviewMonitorService,
    private val deliveryQaBugfixService: DeliveryQaBugfixService,
    private val tenancy: Tenancy,
) : Job {
    override fun execute(context: JobExecutionContext) =
        tenancy.forEachActiveProject("review-monitor") {
            prReviewMonitorService.checkActiveReviews()
            try {
                prReviewMonitorService.refreshUnwatchedPrInfo()
            } catch (e: Exception) {
                logger.warn { "PR Info pass failed: ${e.message}" }
            }
            try {
                deliveryQaBugfixService.monitorFixPrs()
            } catch (e: Exception) {
                logger.warn { "qa-bugfix monitorFixPrs failed: ${e.message}" }
            }
        }
}
