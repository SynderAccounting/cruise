package com.synder.cruise.integration.controller

import com.synder.cruise.integration.IntegrationHealth
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.settings.domain.SettingLevel
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.TenantSource
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.mockito.Mockito.`when`
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder

/** A connection is tested as the open project uses it, or — for a card of organization settings — as its organization has it. */
class IntegrationHealthControllerTest {
    /** The tenant each check ran as: what decides whose connection it read. */
    private val ranAs = mutableListOf<Tenant?>()

    private val health =
        Mockito.mock(IntegrationHealth::class.java).also {
            `when`(it.checks()).thenReturn(
                mapOf(
                    "jira" to {
                        ranAs += TenantContext.get()
                        true
                    },
                ),
            )
        }

    private val controller = IntegrationHealthController(health, TenantSource { TenantContext.get() })
    private val web = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme-web")

    @Test
    fun `a connection is tested as the open project uses it`() {
        val answer = TenantContext.run(web) { controller.healthOne("jira", null) }

        assertThat(answer.body).containsEntry("status", "UP")
        assertThat(ranAs).containsExactly(web)
    }

    @AfterEach
    fun signOut() = SecurityContextHolder.clearContext()

    @Test
    fun `with level ORG it is tested as the organization has it, past the project's override`() {
        signedInAs(Roles.MANAGER)

        TenantContext.run(web) { controller.healthOne("jira", SettingLevel.ORG) }

        assertThat(ranAs).containsExactly(Tenant(web.orgId, null))
    }

    /** A Project Manager or Lead tests the connections as their project uses them; the organization's own are its manager's. */
    @Test
    fun `a project manager or lead tests no connection as the organization has it`() {
        for (role in listOf(Roles.PROJECT_MANAGER, Roles.LEAD)) {
            ranAs.clear()
            signedInAs(role)

            assertThatThrownBy { TenantContext.run(web) { controller.healthOne("jira", SettingLevel.ORG) } }
                .`as`(role)
                .isInstanceOf(AccessDeniedException::class.java)
                .hasMessage("Only a manager of the organization tests its own connections")
            assertThat(TenantContext.run(web) { controller.healthOne("jira", SettingLevel.PROJECT) }.body).containsEntry("status", "UP")
            assertThat(ranAs).`as`(role).containsExactly(web)
        }
    }

    private fun signedInAs(role: String) {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("someone@acme.example", null, listOf(SimpleGrantedAuthority("ROLE_$role")))
    }

    /** A card of organization settings needs an organization: none open, or the platform's own work, is a 400 that tests nothing. */
    @Test
    fun `with no organization open there is no organization's connection to test`() {
        for (tenant in listOf(null, Tenant.PLATFORM)) {
            assertThatThrownBy { TenantContext.run(tenant) { controller.healthOne("jira", SettingLevel.ORG) } }
                .`as`("$tenant")
                .isInstanceOf(IllegalArgumentException::class.java)
                .hasMessage("Open an organization to test its connections")
        }
        assertThat(ranAs).isEmpty()
    }

    @Test
    fun `the server has no connection of its own to test`() {
        assertThatThrownBy { TenantContext.run(web) { controller.healthOne("jira", SettingLevel.PLATFORM) } }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThat(ranAs).isEmpty()
    }
}
