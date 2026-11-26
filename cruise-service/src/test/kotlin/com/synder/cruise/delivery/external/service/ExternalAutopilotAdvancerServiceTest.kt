package com.synder.cruise.delivery.external.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.DeliveryService
import com.synder.cruise.delivery.service.taskLogSpy
import com.synder.cruise.delivery.service.textAppendedTo
import com.synder.cruise.shared.jpa.BaseEntity
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`

/** The autopilot after an external agent's result: it hands a task onward, and never closes one. */
class ExternalAutopilotAdvancerServiceTest {
    private val taskRepository = mock(DeliveryTaskRepository::class.java)
    private val deliveryService = mock(DeliveryService::class.java)
    private val taskLog = taskLogSpy(taskRepository)
    private val advancer = ExternalAutopilotAdvancerService(taskRepository, deliveryService, taskLog)

    /** An autopilot task with [phases], waiting for approval in [phase], as an agent's clean result leaves it. */
    private fun waiting(
        phases: String,
        phase: DeliveryPhase,
    ): DeliveryTask {
        val task = DeliveryTask(issueKey = "ACME-7", phases = phases, phase = phase, phaseStatus = PhaseStatus.WAITING_APPROVAL)
        task.autopilot = true
        val id = UUID.randomUUID()
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(task, id)
        `when`(taskRepository.findById(id)).thenReturn(Optional.of(task))
        return task
    }

    @Test
    fun `moves an autopilot task on to its next phase and starts it`() {
        val task = waiting("RESEARCH,IMPLEMENT,REVIEW", DeliveryPhase.IMPLEMENT)

        advancer.advanceIfAutopilot(task.id!!)

        verify(deliveryService).advancePhase(task.id!!, true)
    }

    /** Leaving the last phase closes the task and tells Jira to merge to prod — a person's call. */
    @Test
    fun `leaves a task in its last phase for a person to close`() {
        val task = waiting("RESEARCH,IMPLEMENT", DeliveryPhase.IMPLEMENT)

        advancer.advanceIfAutopilot(task.id!!)

        verifyNoInteractions(deliveryService)
        assertThat(taskLog.textAppendedTo(task)).contains("the autopilot stops at IMPLEMENT")
    }
}
