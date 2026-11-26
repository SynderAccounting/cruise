package com.synder.cruise.dashboard.controller

import com.synder.cruise.dashboard.service.DashboardService
import com.synder.cruise.delivery.repository.DeliveryPhaseTimingRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.ConnectionState
import com.synder.cruise.integration.IntegrationHealth
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.security.core.userdetails.User

/** Why a connection is down is told to whoever changes it: the organization's managers, the project's Project Managers and Leads. */
class DashboardControllerTest {
    private val health = mock(IntegrationHealth::class.java)
    private val controller =
        DashboardController(DashboardService(mock(DeliveryTaskRepository::class.java), mock(DeliveryPhaseTimingRepository::class.java), health))

    init {
        `when`(health.states(detailed = false)).thenReturn(linkedMapOf("jira" to ConnectionState(up = false)))
        `when`(health.states(detailed = true)).thenReturn(linkedMapOf("jira" to ConnectionState(up = false, reason = "Jira refused the token")))
    }

    @Test
    fun `a manager, project manager or lead reads why a connection is down, a developer only that it is`() {
        for (role in listOf(Roles.MANAGER, Roles.PROJECT_MANAGER, Roles.LEAD)) {
            assertThat(problemsOf(role)).describedAs(role).containsEntry("jira", "Jira refused the token")
        }
        assertThat(problemsOf(Roles.DEVELOPER)).isEmpty()
    }

    /** The answer's reasons for a person holding [role], in a project of their own so no cached answer is read. */
    private fun problemsOf(role: String): Map<String, String> {
        val user =
            User
                .withUsername("someone@acme.example")
                .password("")
                .authorities("ROLE_$role")
                .build()
        val answer = TenantContext.run(Tenant(UUID.randomUUID(), UUID.randomUUID())) { controller.connections(user) }
        assertThat(answer.body!!.integrations).containsEntry("jira", "DOWN")
        return answer.body!!.integrationProblems
    }
}
