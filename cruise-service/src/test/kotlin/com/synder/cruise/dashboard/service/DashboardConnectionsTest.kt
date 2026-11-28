package com.synder.cruise.dashboard.service

import com.synder.cruise.delivery.repository.DeliveryPhaseTimingRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.ConnectionState
import com.synder.cruise.integration.IntegrationHealth
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

/** One check of the connections answers the Dashboard for a minute — per project, and a manager's apart from a member's. */
class DashboardConnectionsTest {
    private class MovableClock(
        var now: Instant,
    ) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId?): Clock = this

        override fun instant(): Instant = now
    }

    private val health = mock(IntegrationHealth::class.java)
    private val clock = MovableClock(Instant.parse("2026-11-19T10:00:00Z"))
    private val service =
        DashboardService(mock(DeliveryTaskRepository::class.java), mock(DeliveryPhaseTimingRepository::class.java), health, clock = clock)

    private val acme = Tenant(UUID.randomUUID(), UUID.randomUUID())
    private val globex = Tenant(UUID.randomUUID(), UUID.randomUUID())

    init {
        `when`(health.states(detailed = false)).thenReturn(linkedMapOf("github" to ConnectionState(up = true)))
        `when`(health.states(detailed = true)).thenReturn(linkedMapOf("jira" to ConnectionState(up = false, reason = "Jira refused the token")))
    }

    @Test
    fun `a second look within a minute is answered from the first check, a later one checks again`() {
        TenantContext.run(acme) { service.connections(isManager = false) }
        clock.now = clock.now.plus(Duration.ofSeconds(59))
        val cached = TenantContext.run(acme) { service.connections(isManager = false) }

        verify(health, times(1)).states(detailed = false)
        assertThat(cached.checkedAt).isEqualTo(Instant.parse("2026-11-19T10:00:00Z"))

        clock.now = clock.now.plus(Duration.ofSeconds(1))
        val fresh = TenantContext.run(acme) { service.connections(isManager = false) }

        verify(health, times(2)).states(detailed = false)
        assertThat(fresh.checkedAt).isEqualTo(Instant.parse("2026-11-19T10:01:00Z"))
        assertThat(fresh.integrations).containsEntry("github", "UP").hasSize(1)
    }

    @Test
    fun `each project and each kind of viewer is checked for itself`() {
        TenantContext.run(acme) { service.connections(isManager = false) }
        TenantContext.run(globex) { service.connections(isManager = false) }
        val manager = TenantContext.run(acme) { service.connections(isManager = true) }

        verify(health, times(2)).states(detailed = false)
        verify(health, times(1)).states(detailed = true)
        assertThat(manager.integrations).containsEntry("jira", "DOWN")
        assertThat(manager.integrationProblems).containsEntry("jira", "Jira refused the token")
    }
}
