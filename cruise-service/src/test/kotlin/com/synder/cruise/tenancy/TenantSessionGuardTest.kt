package com.synder.cruise.tenancy

import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * The guard remembers what the thread ran as when its session opened — nobody included — and
 * reports a statement prepared while the thread runs as anything else: no tenant set in a session opened as nobody is a
 * path someone forgot to give a tenant, which the session was not opened for.
 */
class TenantSessionGuardTest {
    private val acme = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme")
    private val warnings = CopyOnWriteArrayList<String>()
    private val logReport = TenantSessionGuard.warn

    @BeforeEach
    fun observeReports() {
        TenantSessionGuard.warn = { warnings += it }
    }

    @AfterEach
    fun restoreReports() {
        TenantSessionGuard.warn = logReport
    }

    /** This class's reports only: another test of this JVM may report from a thread of its own meanwhile. */
    private fun reported() = warnings.filter { "TenantSessionGuardTest" in it }

    @Test
    fun `a statement with no tenant set in a session opened as nobody is reported`() {
        val guard = TenantContext.runAsNobody { TenantSessionGuard() }

        TenantContext.run(null) { guard.jdbcPrepareStatementStart() }

        assertThat(reported()).singleElement().asString().contains("ran with no tenant set, in a session opened with nobody")
    }

    @Test
    fun `a statement as nobody in a session opened with no tenant is reported`() {
        val guard = TenantContext.run(null) { TenantSessionGuard() }

        TenantContext.runAsNobody { guard.jdbcPrepareStatementStart() }

        assertThat(reported()).singleElement().asString().contains("ran with nobody set, in a session opened with no tenant")
    }

    @Test
    fun `a statement as nobody in a session opened as nobody is not reported, nor one as the tenant the session opened with`() {
        val asNobody = TenantContext.runAsNobody { TenantSessionGuard() }
        val asAcme = TenantContext.run(acme) { TenantSessionGuard() }

        TenantContext.runAsNobody { asNobody.jdbcPrepareStatementStart() }
        TenantContext.run(acme) { asAcme.jdbcPrepareStatementStart() }

        assertThat(reported()).isEmpty()
    }
}
