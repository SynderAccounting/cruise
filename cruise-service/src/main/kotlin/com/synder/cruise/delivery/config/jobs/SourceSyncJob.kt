package com.synder.cruise.delivery.config.jobs

import com.synder.cruise.delivery.github.service.GitHubIssueIntakeService
import com.synder.cruise.delivery.service.DeliveryJiraSyncService
import com.synder.cruise.tenancy.Tenancy
import org.quartz.DisallowConcurrentExecution
import org.quartz.Job
import org.quartz.JobExecutionContext
import org.springframework.stereotype.Component

/**
 * Quartz job that syncs delivery tasks from the project's sources: Jira, then GitHub issues.
 * Delegates to [DeliveryJiraSyncService.scheduledSync], which itself applies the
 * JIRA_SYNC_ENABLED gate and wraps [DeliveryJiraSyncService.syncFromJira] in try/catch, and to
 * [GitHubIssueIntakeService.scheduledSync], which runs only where the project takes GitHub issues.
 * A slow run cannot overlap itself (see [DisallowConcurrentExecution]).
 * Runs once per live project of every active organization ([Tenancy.forEachActiveProject]).
 */
@Component
@DisallowConcurrentExecution
class SourceSyncJob(
    private val deliveryJiraSyncService: DeliveryJiraSyncService,
    private val gitHubIssueIntakeService: GitHubIssueIntakeService,
    private val tenancy: Tenancy,
) : Job {
    override fun execute(context: JobExecutionContext) =
        tenancy.forEachActiveProject("source-sync") {
            deliveryJiraSyncService.scheduledSync()
            gitHubIssueIntakeService.scheduledSync()
        }
}
