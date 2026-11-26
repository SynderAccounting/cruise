package com.synder.cruise.delivery.config.jobs

import com.synder.cruise.delivery.service.DeliveryQueueService
import com.synder.cruise.tenancy.Tenancy
import org.quartz.DisallowConcurrentExecution
import org.quartz.Job
import org.quartz.JobExecutionContext
import org.springframework.stereotype.Component

/**
 * Quartz job that processes the delivery auto-start queue.
 * Delegates to [DeliveryQueueService.processQueue]. A slow run cannot overlap itself
 * (see [DisallowConcurrentExecution]).
 * Runs once per live project of every active organization ([Tenancy.forEachActiveProject]), in an order fair by
 * organization that moves on each tick ([QueueTurns]), so no project — and no organization with many — takes every free
 * session.
 */
@Component
@DisallowConcurrentExecution
class QueueJob(
    private val deliveryQueueService: DeliveryQueueService,
    private val tenancy: Tenancy,
    private val turns: QueueTurns,
) : Job {
    override fun execute(context: JobExecutionContext) = tenancy.forEachActiveProject("queue", turns::next) { deliveryQueueService.processQueue() }
}
