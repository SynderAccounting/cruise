package com.synder.cruise.security.service

import com.synder.cruise.configuration.WebSocketSessions
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.OrganizationSessionStops
import com.synder.cruise.integration.OutboundAddressPolicy
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.SimpleTransactionStatus

/**
 * What the database cannot be made to do on cue around a suspend: what follows its commit failing, a suspend of an
 * organization suspended already, and of one that is not active. The rest runs over HTTP (AdminOrganizationsIntegrationTest).
 */
class OrganizationAdministrationServiceTest {
    private val organizations = mock(OrganizationRepository::class.java)
    private val members = mock(OrgMemberRepository::class.java)
    private val sessions = mock(OrganizationSessionStops::class.java)
    private val sockets = mock(WebSocketSessions::class.java)
    private val transactions = mock(PlatformTransactionManager::class.java)
    private val addresses = mock(OutboundAddressPolicy::class.java)
    private val tasks = mock(DeliveryTaskRepository::class.java)
    private val id = UUID.randomUUID()

    init {
        doAnswer { it.arguments[0] }.`when`(organizations).save(any(Organization::class.java))
        `when`(transactions.getTransaction(any(TransactionDefinition::class.java))).thenReturn(SimpleTransactionStatus())
    }

    @Test
    fun `a committed suspend is answered with its row though stopping what the organization runs fails`() {
        val globex = globex(OrganizationStatus.ACTIVE)
        `when`(sessions.stopLocalSessions(id)).thenThrow(DataAccessResourceFailureException("connection refused"))
        `when`(members.findByOrgId(id)).thenThrow(DataAccessResourceFailureException("connection refused"))

        val row = administration().suspend(id, " Unpaid invoice ", "ada@acme.example")

        assertThat(row.status).isEqualTo("SUSPENDED")
        assertThat(row.statusReason).isEqualTo("Unpaid invoice")
        assertThat(row.statusChangedAt).isNotNull()
        verify(organizations).save(globex)
        verify(sessions).stopLocalSessions(id)
    }

    @Test
    fun `suspending a suspended organization keeps how it was suspended and stops what it runs again`() {
        val globex = globex(OrganizationStatus.SUSPENDED).apply { statusReason = "Once" }

        val row = administration().suspend(id, "Twice", "ada@acme.example")

        assertThat(row.status).isEqualTo("SUSPENDED")
        assertThat(row.statusReason).isEqualTo("Once")
        verify(organizations, never()).save(globex)
        verify(sessions).stopLocalSessions(id)
    }

    @Test
    fun `an organization that is not active is not suspended, so resuming it never makes it active`() {
        for (status in listOf(OrganizationStatus.PENDING, OrganizationStatus.ARCHIVED)) {
            val globex = globex(status)

            assertThatThrownBy { administration().suspend(id, "No", "ada@acme.example") }
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessage("Globex is ${status.name.lowercase()}: only an active organization can be suspended")
            assertThat(globex.status).isEqualTo(status)
        }
        verify(organizations, never()).save(any(Organization::class.java))
        verifyNoInteractions(sessions)
    }

    /** Nothing runs as the seed project by default: it is suspended, and its local sessions turned off, as any organization. */
    @Test
    fun `the seed organization can be suspended and its local sessions turned off, as any organization`() {
        val seed = seedOrganization()

        assertThat(administration().setLocalSessions(SeedTenancy.ORG_ID, false, "ada@acme.example").localSessions).isFalse()
        val suspended = administration().suspend(SeedTenancy.ORG_ID, "Moving on", "ada@acme.example")

        assertThat(suspended.status).isEqualTo("SUSPENDED")
        assertThat(seed.status).isEqualTo(OrganizationStatus.SUSPENDED)
        verify(sessions).stopLocalSessions(SeedTenancy.ORG_ID)
    }

    /** The outbound exemption: the flag the policy reads, which it reads again at once after the switch. */
    @Test
    fun `the outbound exemption switch sets the organization's flag, and the policy reads it again at once`() {
        val globex = globex(OrganizationStatus.ACTIVE)

        val on = administration().setOutboundExempt(id, true, "ada@acme.example")

        assertThat(on.outboundExempt).isTrue()
        assertThat(globex.outboundExempt).isTrue()
        verify(organizations).save(globex)
        verify(addresses).forget(id)
        assertThat(administration().setOutboundExempt(id, false, "ada@acme.example").outboundExempt).isFalse()
        assertThat(globex.statusChangedAt).describedAs("no change of status is stamped").isNull()
    }

    /** Session limits: an organization's own session limit — 1 or more, or none of its own; below 1 is a bad request. */
    @Test
    fun `the session limit is set, cleared for the server's alone, and never below 1`() {
        val globex = globex(OrganizationStatus.ACTIVE).apply { sessionLimit = 1 }

        assertThat(administration().setSessionLimit(id, 3, "ada@acme.example").sessionLimit).isEqualTo(3)
        assertThat(globex.sessionLimit).isEqualTo(3)
        assertThat(administration().setSessionLimit(id, null, "ada@acme.example").sessionLimit).isNull()
        assertThat(globex.sessionLimit).isNull()
        assertThatThrownBy { administration().setSessionLimit(id, 0, "ada@acme.example") }.isInstanceOf(IllegalArgumentException::class.java)
        assertThat(globex.sessionLimit).describedAs("a refused limit changes nothing").isNull()
        assertThat(globex.statusChangedAt).describedAs("no change of status is stamped").isNull()
    }

    /** QA is the organization's switch: on at once, and off only when none of its tasks is being tested. */
    @Test
    fun `QA is turned on and off, and stays on while a task of the organization is in a QA phase`() {
        val globex = globex(OrganizationStatus.ACTIVE)
        val qaPhases = listOf("PREPARATION", "TESTING", "TEST_RESULT")

        assertThat(administration().setQa(id, true, "ada@acme.example").qaEnabled).isTrue()
        assertThat(globex.qaEnabled).isTrue()

        `when`(tasks.keysInPhasesOfOrganization(id, qaPhases)).thenReturn(listOf("GLX-21"))
        assertThatThrownBy { administration().setQa(id, false, "ada@acme.example") }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage("QA stays on: GLX-21 is in a QA phase. Finish its testing or take it back to Review first")
        `when`(tasks.keysInPhasesOfOrganization(id, qaPhases)).thenReturn((1..7).map { "GLX-$it" })
        assertThatThrownBy { administration().setQa(id, false, "ada@acme.example") }
            .hasMessage(
                "QA stays on: 7 tasks are in a QA phase (GLX-1, GLX-2, GLX-3, GLX-4, GLX-5 and 2 more). " +
                    "Finish their testing or take them back to Review first",
            )
        assertThat(globex.qaEnabled).describedAs("a refused switch changes nothing").isTrue()

        `when`(tasks.keysInPhasesOfOrganization(id, qaPhases)).thenReturn(emptyList())
        assertThat(administration().setQa(id, false, "ada@acme.example").qaEnabled).isFalse()
        assertThat(globex.qaEnabled).isFalse()
        assertThat(globex.statusChangedAt).describedAs("no change of status is stamped").isNull()
    }

    private fun globex(status: OrganizationStatus): Organization = organization(id, "globex", "Globex", status)

    private fun seedOrganization(): Organization =
        organization(SeedTenancy.ORG_ID, "seed", "Seed", OrganizationStatus.ACTIVE).apply { localSessions = true }

    private fun organization(
        orgId: UUID,
        slug: String,
        name: String,
        status: OrganizationStatus,
    ): Organization {
        val organization = Organization(slug = slug, name = name, status = status)
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(organization, orgId)
        `when`(organizations.findByIdForUpdate(orgId)).thenReturn(organization)
        `when`(organizations.findAll()).thenReturn(listOf(organization))
        return organization
    }

    private fun administration() =
        OrganizationAdministrationService(
            organizations,
            mock(ProjectRepository::class.java),
            members,
            mock(UserRepository::class.java),
            sessions,
            sockets,
            addresses,
            tasks,
            transactionManager = transactions,
        )
}
