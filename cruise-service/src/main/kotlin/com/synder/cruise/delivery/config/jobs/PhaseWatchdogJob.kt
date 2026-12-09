package com.synder.cruise.delivery.config.jobs

import com.synder.cruise.delivery.external.service.ExternalAgentDispatchService
import com.synder.cruise.delivery.needshuman.service.QaSilenceWatch
import com.synder.cruise.delivery.service.DeliveryPhaseWatchdogService
import com.synder.cruise.delivery.service.DeliveryQaBugfixService
import com.synder.cruise.delivery.service.JiraHandoverService
import com.synder.cruise.tenancy.Tenancy
import mu.KotlinLogging
import org.quartz.DisallowConcurrentExecution
import org.quartz.Job
import org.quartz.JobExecutionContext
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Quartz job for hung delivery work idle past the timeout: task phases via
 * [DeliveryPhaseWatchdogService.checkHungPhases], QA bug fixes via
 * [DeliveryQaBugfixService.checkHungFixes], expired external-agent leases via
 * [ExternalAgentDispatchService.sweepExpiredLeases], and QA agents gone silent via [QaSilenceWatch.sweep]. The sweeps are independent — one failing does
 * not skip the others. A slow run cannot overlap itself (see [DisallowConcurrentExecution]).
 * Runs once per live project of every active organization ([Tenancy.forEachActiveProject]).
 */
@Component
@DisallowConcurrentExecution
class PhaseWatchdogJob(
    private val deliveryPhaseWatchdogService: DeliveryPhaseWatchdogService,
    private val deliveryQaBugfixService: DeliveryQaBugfixService,
    private val externalAgentDispatchService: ExternalAgentDispatchService,
    private val jiraHandoverService: JiraHandoverService,
    private val tenancy: Tenancy,
    /** Null only in tests that build the job by hand: no QA agent is watched for silence. */
    private val qaSilenceWatch: QaSilenceWatch? = null,
) : Job {
    override fun execute(context: JobExecutionContext) =
        tenancy.forEachActiveProject("phase-watchdog") {
            try {
                deliveryPhaseWatchdogService.checkHungPhases()
            } catch (e: Exception) {
                logger.warn { "phase-watchdog checkHungPhases failed: ${e.message}" }
            }
            try {
                deliveryQaBugfixService.checkHungFixes()
            } catch (e: Exception) {
                logger.warn { "phase-watchdog checkHungFixes failed: ${e.message}" }
            }
            // Before the lease sweep: a QA hand-over an agent let go is done here, not queued again.
            try {
                jiraHandoverService.sweepAgentHandovers()
            } catch (e: Exception) {
                logger.warn { "phase-watchdog sweepAgentHandovers failed: ${e.message}" }
            }
            try {
                externalAgentDispatchService.sweepExpiredLeases()
            } catch (e: Exception) {
                logger.warn { "phase-watchdog sweepExpiredLeases failed: ${e.message}" }
            }
            try {
                qaSilenceWatch?.sweep()
            } catch (e: Exception) {
                logger.warn { "phase-watchdog QA silence sweep failed: ${e.message}" }
            }
        }
}
