package com.synder.cruise.delivery.config.jobs

import com.synder.cruise.delivery.external.service.ExternalAgentDispatchService
import com.synder.cruise.delivery.github.service.GitHubIssueIntakeService
import com.synder.cruise.delivery.service.DeliveryJiraSyncService
import com.synder.cruise.delivery.service.DeliveryPhaseWatchdogService
import com.synder.cruise.delivery.service.DeliveryQaBugfixService
import com.synder.cruise.delivery.service.DeliveryQueueService
import com.synder.cruise.delivery.service.DeliveryRepoRefreshService
import com.synder.cruise.delivery.service.JiraHandoverService
import com.synder.cruise.delivery.service.PrReviewMonitorService
import com.synder.cruise.tenancy.OrganizationPasses
import com.synder.cruise.tenancy.Tenancy
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.time.Duration
import java.util.Collections
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.quartz.JobExecutionContext

/**
 * Each of the five background jobs, on two active projects: one run of its work per project, as that project — not
 * [PhaseWatchdogJobTest] and [QueueJobTest]'s single-tenant coverage, but the same two-project shape for every job.
 */
class JobsRunPerProjectTest {
    private val acme = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme")
    private val globex = Tenant(UUID.randomUUID(), UUID.randomUUID(), "globex")
    private val tenancy = Tenancy({ listOf(acme, globex) }, { null })
    private val context = mock(JobExecutionContext::class.java)

    @Test
    fun `QueueJob processes the queue once per project`() {
        val queueService = mock(DeliveryQueueService::class.java)
        val seen = mutableListOf<Tenant?>()
        doAnswer {
            seen += TenantContext.get()
            null
        }.`when`(queueService).processQueue()

        QueueJob(queueService, tenancy, QueueTurns()).execute(context)

        assertThat(seen).containsExactly(acme, globex)
    }

    @Test
    fun `SourceSyncJob syncs Jira and GitHub issues once per project`() {
        val jiraSyncService = mock(DeliveryJiraSyncService::class.java)
        val gitHubIntake = mock(GitHubIssueIntakeService::class.java)
        val seen = mutableListOf<String>()
        doAnswer {
            seen += "jira ${TenantContext.get()?.projectId}"
            null
        }.`when`(jiraSyncService).scheduledSync()
        doAnswer {
            seen += "github ${TenantContext.get()?.projectId}"
            null
        }.`when`(gitHubIntake).scheduledSync()

        SourceSyncJob(jiraSyncService, gitHubIntake, tenancy).execute(context)

        assertThat(seen).containsExactly(
            "jira ${acme.projectId}",
            "github ${acme.projectId}",
            "jira ${globex.projectId}",
            "github ${globex.projectId}",
        )
    }

    @Test
    fun `RepoRefreshJob refreshes once per project`() {
        val repoRefreshService = mock(DeliveryRepoRefreshService::class.java)
        val seen = mutableListOf<Tenant?>()
        doAnswer {
            seen += TenantContext.get()
            null
        }.`when`(repoRefreshService).scheduledRefresh()

        RepoRefreshJob(repoRefreshService, tenancy).execute(context)

        assertThat(seen).containsExactly(acme, globex)
    }

    /** The two projects are of two organizations, checked side by side: in either order. */
    @Test
    fun `ReviewMonitorJob checks active reviews once per project`() {
        val reviewMonitorService = mock(PrReviewMonitorService::class.java)
        val qaBugfixService = mock(DeliveryQaBugfixService::class.java)
        val seen = Collections.synchronizedList(mutableListOf<Tenant?>())
        doAnswer {
            seen += TenantContext.get()
            null
        }.`when`(reviewMonitorService).checkActiveReviews()
        val passes = OrganizationPasses("review-monitor", tenancy, 2)

        try {
            ReviewMonitorJob(reviewMonitorService, qaBugfixService, passes).execute(context)
            assertThat(passes.awaitIdle(Duration.ofSeconds(5))).isTrue()
        } finally {
            passes.shutDown()
        }

        assertThat(seen).containsExactlyInAnyOrder(acme, globex)
    }

    @Test
    fun `PhaseWatchdogJob checks hung phases once per project`() {
        val watchdogService = mock(DeliveryPhaseWatchdogService::class.java)
        val qaBugfixService = mock(DeliveryQaBugfixService::class.java)
        val externalAgentDispatchService = mock(ExternalAgentDispatchService::class.java)
        val jiraHandoverService = mock(JiraHandoverService::class.java)
        val seen = mutableListOf<Tenant?>()
        doAnswer {
            seen += TenantContext.get()
            null
        }.`when`(watchdogService).checkHungPhases()

        PhaseWatchdogJob(watchdogService, qaBugfixService, externalAgentDispatchService, jiraHandoverService, tenancy).execute(context)

        assertThat(seen).containsExactly(acme, globex)
    }
}
