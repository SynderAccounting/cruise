package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.notifications.EventType
import com.synder.cruise.notifications.NotificationEvent
import com.synder.cruise.notifications.service.NotifierService
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`

/** A phase that ended is announced as waiting for a person only while the task still waits in it: never one the autopilot moved on. */
class PhaseWaitingNoticeTest {
    private val tasks = mock(DeliveryTaskRepository::class.java)
    private val notifier = mock(NotifierService::class.java)
    private val notice = PhaseWaitingNotice(tasks, notifier)
    private val id = UUID.randomUUID()

    @Test
    fun `a phase still waiting in place is announced with the phase and the one after it`() {
        given(DeliveryPhase.PLAN, PhaseStatus.WAITING_APPROVAL)

        notice.announce(id, DeliveryPhase.PLAN)

        // Read off the mock's calls: a captor's null would break a Kotlin parameter that takes none.
        val event =
            mockingDetails(notifier)
                .invocations
                .single { it.method.name == "notify" }
                .arguments
                .single() as NotificationEvent
        assertThat(event.type).isEqualTo(EventType.PHASE_WAITING)
        assertThat(event.phase).isEqualTo(DeliveryPhase.PLAN)
        assertThat(event.fields).isEqualTo(mapOf("phase" to "Plan", "nextPhase" to "Implement"))
    }

    @Test
    fun `a phase the autopilot carried on, or one that failed, is not announced`() {
        given(DeliveryPhase.IMPLEMENT, PhaseStatus.RUNNING)
        notice.announce(id, DeliveryPhase.PLAN)

        given(DeliveryPhase.PLAN, PhaseStatus.FAILED)
        notice.announce(id, DeliveryPhase.PLAN)

        verifyNoInteractions(notifier)
    }

    private fun given(
        phase: DeliveryPhase,
        status: PhaseStatus,
    ) {
        val task = DeliveryTask(issueKey = "ACM-7", phases = "RESEARCH,PLAN,IMPLEMENT,REVIEW", phase = phase, phaseStatus = status)
        `when`(tasks.findById(id)).thenReturn(Optional.of(task))
    }
}
