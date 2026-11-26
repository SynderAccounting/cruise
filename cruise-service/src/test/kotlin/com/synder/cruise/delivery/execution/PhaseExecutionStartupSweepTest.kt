package com.synder.cruise.delivery.execution

import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito.anyList
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension

@ExtendWith(MockitoExtension::class)
class PhaseExecutionStartupSweepTest {
    @Mock lateinit var executionRepository: PhaseExecutionRepository

    private fun runningRecord() =
        PhaseExecution(
            taskId = UUID.randomUUID(),
            kind = ExecutionKind.PHASE,
            issueKey = "DEV-1",
            phaseKey = "IMPLEMENT",
            state = ExecutionState.RUNNING,
        )

    @Test
    fun `boot marks every RUNNING record ABANDONED with the reason`() {
        val orphans = listOf(runningRecord(), runningRecord())
        `when`(executionRepository.findByState(ExecutionState.RUNNING)).thenReturn(orphans)

        PhaseExecutionStartupSweep(executionRepository).sweepOrphanedExecutions()

        orphans.forEach {
            assertEquals(ExecutionState.ABANDONED, it.state)
            assertEquals("orphaned by a server restart", it.error)
            assertNotNull(it.finishedAt)
        }
        verify(executionRepository).saveAll(orphans)
    }

    @Test
    fun `a clean boot saves nothing`() {
        `when`(executionRepository.findByState(ExecutionState.RUNNING)).thenReturn(emptyList())

        PhaseExecutionStartupSweep(executionRepository).sweepOrphanedExecutions()

        verify(executionRepository, never()).saveAll(anyList())
    }
}
