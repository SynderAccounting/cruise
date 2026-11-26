package com.synder.cruise.delivery.external

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryAgent
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.external.service.AgentApiService
import com.synder.cruise.delivery.external.service.EXTERNAL_WORKER_ID
import com.synder.cruise.delivery.external.service.ExternalResultProcessorService
import com.synder.cruise.delivery.external.service.QaAgentService
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.delivery.service.JiraImageStore
import com.synder.cruise.delivery.service.taskLogSpy
import com.synder.cruise.delivery.snapshot.RunFacts
import com.synder.cruise.shared.jpa.BaseEntity
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder

/** An external run's drift is worked out at its claim, when its work order reads its settings — after the lease is taken. */
class AgentApiServiceClaimFactsTest {
    private val executions = mock(PhaseExecutionRepository::class.java)
    private val tasks = mock(DeliveryTaskRepository::class.java)
    private val agents = mock(DeliveryAgentRepository::class.java)
    private val settings = mock(DeliverySettingsResolver::class.java)
    private val facts = mock(RunFacts::class.java)

    private val service =
        AgentApiService(
            executions,
            tasks,
            agents,
            settings,
            mock(AgentClaimPayloadBuilder::class.java),
            mock(ExternalResultProcessorService::class.java),
            mock(JiraImageStore::class.java),
            mock(QaAgentService::class.java),
            taskLogSpy(tasks),
            runFacts = facts,
        )

    private val run =
        PhaseExecution(
            taskId = UUID.randomUUID(),
            kind = ExecutionKind.PHASE,
            issueKey = "CRUISE-43",
            repo = "backend",
            phaseKey = "IMPLEMENT",
            workerId = EXTERNAL_WORKER_ID,
            state = ExecutionState.PENDING,
            settingsVersion = 1,
        ).also {
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
                .set(it, UUID.randomUUID())
        }

    /** The run as it was when its drift was asked for. */
    private var stateAtFacts: ExecutionState? = null

    @BeforeEach
    fun setUp() {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("implement-bot-1", null, listOf(SimpleGrantedAuthority("ROLE_AGENT")))
        `when`(agents.findByName("implement-bot-1"))
            .thenReturn(DeliveryAgent(name = "implement-bot-1", ownerEmail = "kate@acme.example", phases = "IMPLEMENT"))
        `when`(settings.getInt(ArgumentMatchers.anyString(), ArgumentMatchers.anyInt())).thenAnswer { it.arguments[1] }
        `when`(executions.findByIdForUpdate(run.id!!)).thenReturn(run)
        `when`(executions.save(ArgumentMatchers.any(PhaseExecution::class.java))).thenAnswer { it.arguments[0] }
        `when`(tasks.findById(run.taskId!!)).thenReturn(Optional.empty())
        doAnswer {
            stateAtFacts = run.state
            null
        }.`when`(facts).atClaim(run)
    }

    @AfterEach
    fun tearDown() {
        SecurityContextHolder.clearContext()
    }

    @Test
    fun `a claim keeps the run's drift once the lease is taken`() {
        service.claim(run.id!!)

        verify(facts).atClaim(run)
        assertThat(stateAtFacts).isEqualTo(ExecutionState.CLAIMED)
    }

    @Test
    fun `a refused claim keeps no drift`() {
        run.state = ExecutionState.CLAIMED

        runCatching { service.claim(run.id!!) }

        verify(facts, never()).atClaim(run)
    }
}
