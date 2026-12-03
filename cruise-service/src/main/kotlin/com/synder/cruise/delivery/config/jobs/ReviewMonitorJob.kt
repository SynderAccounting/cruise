package com.synder.cruise.delivery.config.jobs

import com.synder.cruise.delivery.service.DeliveryQaBugfixService
import com.synder.cruise.delivery.service.PrReviewMonitorService
import com.synder.cruise.tenancy.OrganizationPasses
import mu.KotlinLogging
import org.quartz.DisallowConcurrentExecution
import org.quartz.Job
import org.quartz.JobExecutionContext
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Quartz job that checks active PR reviews (task PRs), the PR Info of the pull requests no longer watched, and QA
 * bug-fix PRs. Delegates to [PrReviewMonitorService.checkActiveReviews], [PrReviewMonitorService.refreshUnwatchedPrInfo]
 * and [DeliveryQaBugfixService.monitorFixPrs], once per live project of every active organization — the organizations
 * side by side, each one's projects in turn ([OrganizationPasses]). A run hands the passes out and returns: an organization
 * whose pass of the run before is still under way is left to it, and holds up no other organization's.
 */
@Component
@DisallowConcurrentExecution
class ReviewMonitorJob(
    private val prReviewMonitorService: PrReviewMonitorService,
    private val deliveryQaBugfixService: DeliveryQaBugfixService,
    private val reviewMonitorPasses: OrganizationPasses,
) : Job {
    override fun execute(context: JobExecutionContext) =
        reviewMonitorPasses.runRound {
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
