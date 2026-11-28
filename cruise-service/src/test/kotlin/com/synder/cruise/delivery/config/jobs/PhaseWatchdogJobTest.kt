package com.synder.cruise.delivery.config.jobs

import com.synder.cruise.delivery.external.service.ExternalAgentDispatchService
import com.synder.cruise.delivery.service.DeliveryPhaseWatchdogService
import com.synder.cruise.delivery.service.DeliveryQaBugfixService
import com.synder.cruise.delivery.service.JiraHandoverService
import com.synder.cruise.tenancy.TestTenancy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.junit.jupiter.MockitoExtension
import org.quartz.JobExecutionContext

@ExtendWith(MockitoExtension::class)
class PhaseWatchdogJobTest {
    @Mock lateinit var deliveryPhaseWatchdogService: DeliveryPhaseWatchdogService

    @Mock lateinit var deliveryQaBugfixService: DeliveryQaBugfixService

    @Mock lateinit var externalAgentDispatchService: ExternalAgentDispatchService

    @Mock lateinit var jiraHandoverService: JiraHandoverService

    @Test
    fun `runs the phase sweep, the bug-fix sweep and the lease sweep`() {
        PhaseWatchdogJob(
            deliveryPhaseWatchdogService,
            deliveryQaBugfixService,
            externalAgentDispatchService,
            jiraHandoverService,
            TestTenancy.single(),
        ).execute(mock(JobExecutionContext::class.java))

        verify(deliveryPhaseWatchdogService).checkHungPhases()
        verify(deliveryQaBugfixService).checkHungFixes()
        verify(externalAgentDispatchService).sweepExpiredLeases()
    }

    /** A QA hand-over an agent let go is done locally; the lease sweep would otherwise queue it again. */
    @Test
    fun `gives agents' abandoned hand-overs to local sessions before the lease sweep`() {
        PhaseWatchdogJob(
            deliveryPhaseWatchdogService,
            deliveryQaBugfixService,
            externalAgentDispatchService,
            jiraHandoverService,
            TestTenancy.single(),
        ).execute(mock(JobExecutionContext::class.java))

        val order = inOrder(jiraHandoverService, externalAgentDispatchService)
        order.verify(jiraHandoverService).sweepAgentHandovers()
        order.verify(externalAgentDispatchService).sweepExpiredLeases()
    }

    @Test
    fun `still runs the later sweeps when the phase sweep throws`() {
        doThrow(RuntimeException("boom")).`when`(deliveryPhaseWatchdogService).checkHungPhases()

        PhaseWatchdogJob(
            deliveryPhaseWatchdogService,
            deliveryQaBugfixService,
            externalAgentDispatchService,
            jiraHandoverService,
            TestTenancy.single(),
        ).execute(mock(JobExecutionContext::class.java))

        verify(deliveryQaBugfixService).checkHungFixes()
        verify(externalAgentDispatchService).sweepExpiredLeases()
    }
}
