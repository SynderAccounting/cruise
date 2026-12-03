package com.synder.cruise.delivery.config.jobs

import com.synder.cruise.delivery.service.DeliveryQaBugfixService
import com.synder.cruise.delivery.service.PrReviewMonitorService
import com.synder.cruise.tenancy.OrganizationPasses
import com.synder.cruise.tenancy.Tenancy
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.time.Duration
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.quartz.JobExecutionContext

/** The review monitor's organizations side by side: one organization whose GitHub is slow holds up no other's reviews. */
class ReviewMonitorJobTest {
    private val acme = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme")
    private val globex = Tenant(UUID.randomUUID(), UUID.randomUUID(), "globex")
    private val passes = OrganizationPasses("review-monitor", Tenancy({ listOf(acme, globex) }, { null }), 4)
    private val reviewMonitorService = mock(PrReviewMonitorService::class.java)
    private val job = ReviewMonitorJob(reviewMonitorService, mock(DeliveryQaBugfixService::class.java), passes)
    private val release = CountDownLatch(1)

    @AfterEach
    fun stop() {
        release.countDown()
        passes.shutDown()
    }

    @Test
    fun `one organization's slow review check holds up neither the run nor another organization's check`() {
        val checked = Collections.synchronizedList(mutableListOf<Tenant?>())
        val acmeWaits = CountDownLatch(1)
        val globexChecked = CountDownLatch(1)
        doAnswer {
            val tenant = TenantContext.get()
            checked += tenant
            if (tenant == acme) {
                acmeWaits.countDown()
                release.await(10, TimeUnit.SECONDS)
            } else {
                globexChecked.countDown()
            }
            null
        }.`when`(reviewMonitorService).checkActiveReviews()

        // The run hands the passes out and returns, acme's GitHub notwithstanding.
        CompletableFuture.runAsync { job.execute(mock(JobExecutionContext::class.java)) }.get(5, TimeUnit.SECONDS)

        assertThat(acmeWaits.await(5, TimeUnit.SECONDS)).isTrue()
        assertThat(globexChecked.await(5, TimeUnit.SECONDS)).describedAs("globex checked while acme waits on GitHub").isTrue()
        release.countDown()
        assertThat(passes.awaitIdle(Duration.ofSeconds(5))).isTrue()
        assertThat(checked).containsExactlyInAnyOrder(acme, globex)
    }
}
