package com.synder.cruise.security.service

import com.synder.cruise.audit.repository.AuditLogRepository
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.process.AgentRun
import com.synder.cruise.delivery.process.AgentRuns
import com.synder.cruise.security.SignUpLimits
import com.synder.cruise.security.SignUpSettings
import com.synder.cruise.security.SignupMode
import com.synder.cruise.security.domain.Role
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.dto.CreateOrganizationRequest
import com.synder.cruise.security.dto.NewOrganizationProject
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.tenancy.domain.OrgMember
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.dao.CannotAcquireLockException
import org.springframework.dao.PessimisticLockingFailureException
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.SimpleTransactionStatus

/**
 * What the database cannot be made to do on cue: give the organization's transaction up on a lock — a deadlock, a lock it
 * could not get. It is tried once more, then answered as the race it is; never a bare 500. The rest runs over HTTP (NewOrganizationScenarios).
 */
class OrganizationOnboardingServiceTest {
    private val organizations = mock(OrganizationRepository::class.java)
    private val members = mock(OrgMemberRepository::class.java)
    private val users = mock(UserRepository::class.java)
    private val roles = mock(RoleRepository::class.java)
    private val signUp = mock(SignUpSettings::class.java)
    private val template = mock(NewOrganizationTemplate::class.java)
    private val transactions = mock(PlatformTransactionManager::class.java)
    private val olga =
        withId(User(email = "olga@acme.example", roles = mutableSetOf(), emailVerifiedAt = Instant.now()), UUID.randomUUID())
    private val olgaId = olga.id!!

    /** The organization the last create saved. */
    private var saved: Organization? = null

    init {
        `when`(users.findByEmail(olga.email)).thenReturn(olga)
        `when`(signUp.mode()).thenReturn(SignupMode.OPEN)
        `when`(template.rows()).thenReturn(emptyMap())
        `when`(roles.findByName(Roles.MANAGER)).thenReturn(Role(name = Roles.MANAGER))
        doAnswer { withId(it.arguments[0] as Organization, UUID.randomUUID()).also { organization -> saved = organization } }
            .`when`(organizations)
            .saveAndFlush(any(Organization::class.java))
        doAnswer { it.arguments[0] }.`when`(members).saveAndFlush(any(OrgMember::class.java))
        `when`(transactions.getTransaction(any(TransactionDefinition::class.java))).thenReturn(SimpleTransactionStatus())
    }

    @Test
    fun `a transaction given up on a lock is tried once more, and the organization is made`() {
        `when`(users.lockById(olgaId)).thenThrow(CannotAcquireLockException("deadlock detected")).thenReturn(olgaId)

        val created = onboarding().create(olga.email, request(), "203.0.113.7")

        assertThat(created.organization.name).isEqualTo("Acme Ltd")
        verify(users, times(2)).lockById(olgaId)
        verify(organizations).saveAndFlush(any(Organization::class.java))
    }

    @Test
    fun `given up on twice while the person reached the limit meanwhile, it is the race's 409 ORGANIZATION_LIMIT`() {
        `when`(users.lockById(olgaId)).thenThrow(CannotAcquireLockException("deadlock detected"))
        `when`(organizations.countByCreatedByAndStatusNot(olgaId, OrganizationStatus.ARCHIVED)).thenReturn(0L, 3L)

        assertThatThrownBy { onboarding().create(olga.email, request(), "203.0.113.7") }
            .isInstanceOfSatisfying(OnboardingRefusal::class.java) {
                assertThat(it.code).isEqualTo(OnboardingRefusal.ORGANIZATION_LIMIT)
                assertThat(it.message).isEqualTo("You can create up to 3 organizations")
            }
        verify(users, times(2)).lockById(olgaId)
        verify(organizations, never()).saveAndFlush(any(Organization::class.java))
    }

    @Test
    fun `given up on twice with the person still below the limit, it is a 409 to try again`() {
        `when`(users.lockById(olgaId)).thenThrow(PessimisticLockingFailureException("could not obtain lock"))

        assertThatThrownBy { onboarding().create(olga.email, request(), "203.0.113.7") }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage("Your organization could not be created at this moment: try again")
        verify(users, times(2)).lockById(olgaId)
    }

    @Test
    fun `while the session sandbox is on and runs here, a new organization's work runs on this server from the start`() {
        onboarding(runs(sandboxed = true, refusal = null)).create(olga.email, request(), "203.0.113.7")

        assertThat(saved!!.localSessions).isTrue()
    }

    @Test
    fun `with the session sandbox off, a new organization starts without local sessions`() {
        onboarding(runs(sandboxed = false, refusal = null)).create(olga.email, request(), "203.0.113.7")

        assertThat(saved!!.localSessions).isFalse()
    }

    @Test
    fun `with the session sandbox on but unable to run here, a new organization starts without local sessions`() {
        onboarding(
            runs(sandboxed = true, refusal = "The session sandbox is on, but it cannot run on this server: no bwrap"),
        ).create(olga.email, request(), "203.0.113.7")

        assertThat(saved!!.localSessions).isFalse()
    }

    @Test
    fun `when the sandbox's state cannot be read, a new organization starts without local sessions`() {
        val broken =
            object : AgentRuns by runs(sandboxed = true, refusal = null) {
                override fun refusal(): String? = throw IllegalStateException("settings unreadable")
            }

        onboarding(broken).create(olga.email, request(), "203.0.113.7")

        assertThat(saved!!.localSessions).isFalse()
    }

    /** A server whose sandbox is [sandboxed] — on — and, when [refusal] says why, cannot run. */
    private fun runs(
        sandboxed: Boolean,
        refusal: String?,
    ): AgentRuns =
        object : AgentRuns {
            override fun refusal(): String? = refusal

            override fun sandboxed(): Boolean = sandboxed

            override fun open(environment: MutableMap<String, String>): AgentRun = error("no run opens while an organization is made")
        }

    private fun request() = CreateOrganizationRequest(name = "Acme Ltd", project = NewOrganizationProject("Storefront", "storefront"))

    private fun onboarding(runs: AgentRuns = AgentRuns.UNCONFINED) =
        OrganizationOnboardingService(
            organizations,
            members,
            users,
            roles,
            mock(SettingsRepository::class.java),
            template,
            OrganizationCreationRule(signUp, organizations, mock(DeliverySettingsResolver::class.java)),
            SignUpLimits(),
            mock(ProjectService::class.java),
            mock(AuditLogRepository::class.java),
            transactions,
            runs,
        ).apply { makeProject = { _, _, _, _ -> throw IllegalStateException("not in this test") } }

    private fun <T : BaseEntity> withId(
        entity: T,
        id: UUID,
    ): T {
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(entity, id)
        return entity
    }
}
