package com.synder.cruise.delivery.config.jobs

import com.synder.cruise.delivery.service.DeliveryRepoRefreshService
import com.synder.cruise.tenancy.Tenancy
import org.quartz.DisallowConcurrentExecution
import org.quartz.Job
import org.quartz.JobExecutionContext
import org.springframework.stereotype.Component

/**
 * Quartz job that refreshes local repo clones (git fetch origin). Delegates to
 * [DeliveryRepoRefreshService.scheduledRefresh], which applies the REPO_REFRESH_ENABLED gate and
 * skips if a refresh is already running. Cannot overlap itself ([DisallowConcurrentExecution]).
 * Runs once per live project of every active organization ([Tenancy.forEachActiveProject]).
 */
@Component
@DisallowConcurrentExecution
class RepoRefreshJob(
    private val deliveryRepoRefreshService: DeliveryRepoRefreshService,
    private val tenancy: Tenancy,
) : Job {
    override fun execute(context: JobExecutionContext) =
        tenancy.forEachActiveProject("repo-refresh") { deliveryRepoRefreshService.scheduledRefresh() }
}
