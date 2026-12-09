package com.synder.cruise.delivery.config.jobs

import com.synder.cruise.notifications.slack.service.TaskChannelStatusService
import com.synder.cruise.tenancy.Tenancy
import mu.KotlinLogging
import org.quartz.DisallowConcurrentExecution
import org.quartz.Job
import org.quartz.JobExecutionContext
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Quartz job that keeps the status pinned in every open task channel up to date ([TaskChannelStatusService.refreshOpenChannels]),
 * once per live project of every active organization ([Tenancy.forEachActiveProject]); a status that did not change is not
 * sent again. A slow run cannot overlap itself (see [DisallowConcurrentExecution]).
 */
@Component
@DisallowConcurrentExecution
class TaskChannelStatusJob(
    private val taskChannelStatusService: TaskChannelStatusService,
    private val tenancy: Tenancy,
) : Job {
    override fun execute(context: JobExecutionContext) =
        tenancy.forEachActiveProject("task-channel-status") {
            try {
                taskChannelStatusService.refreshOpenChannels()
            } catch (e: Exception) {
                logger.warn { "task-channel-status failed: ${e.message}" }
            }
        }
}
