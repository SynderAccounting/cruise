package com.synder.cruise.delivery.config.jobs

import com.synder.cruise.delivery.service.DeliveryQueueService
import com.synder.cruise.tenancy.Tenancy
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.quartz.JobExecutionContext

class QueueJobTest {
    @Test
    fun `the queue is processed once per active project, as that project`() {
        val acme = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme")
        val globex = Tenant(UUID.randomUUID(), UUID.randomUUID(), "globex")
        val seen = mutableListOf<Tenant?>()
        val queue = mock(DeliveryQueueService::class.java)
        doAnswer {
            seen += TenantContext.get()
            null
        }.`when`(queue).processQueue()

        QueueJob(queue, Tenancy({ listOf(acme, globex) }, { null }), QueueTurns()).execute(mock(JobExecutionContext::class.java))

        assertThat(seen).containsExactly(acme, globex)
    }

    /** One free session a tick: the project that goes first takes it, and each tick another project goes first. */
    @Test
    fun `each tick another project goes first`() {
        val projects = (1..3).map { Tenant(UUID.randomUUID(), UUID.randomUUID(), "project-$it") }
        val first = mutableListOf<Tenant?>()
        var startedThisTick = false
        val queue = mock(DeliveryQueueService::class.java)
        doAnswer {
            if (!startedThisTick) first += TenantContext.get()
            startedThisTick = true
            null
        }.`when`(queue).processQueue()
        val job = QueueJob(queue, Tenancy({ projects }, { null }), QueueTurns())

        repeat(6) {
            startedThisTick = false
            job.execute(mock(JobExecutionContext::class.java))
        }

        assertThat(first).containsExactly(projects[0], projects[1], projects[2], projects[0], projects[1], projects[2])
    }

    /**
     * Session limits: one free session a tick, and an organization with three projects against one with one. Each tick the
     * other organization goes first: three projects no longer take three ticks in four.
     */
    @Test
    fun `each tick another organization goes first, however many projects each has`() {
        val acme = UUID.randomUUID()
        val globex = UUID.randomUUID()
        val projects = (1..3).map { Tenant(acme, UUID.randomUUID(), "acme-$it") } + Tenant(globex, UUID.randomUUID(), "globex")
        val first = mutableListOf<UUID?>()
        var startedThisTick = false
        val queue = mock(DeliveryQueueService::class.java)
        doAnswer {
            if (!startedThisTick) first += TenantContext.get()?.orgId
            startedThisTick = true
            null
        }.`when`(queue).processQueue()
        val job = QueueJob(queue, Tenancy({ projects }, { null }), QueueTurns())

        repeat(4) {
            startedThisTick = false
            job.execute(mock(JobExecutionContext::class.java))
        }

        assertThat(first).containsExactly(acme, globex, acme, globex)
    }
}
