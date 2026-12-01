package com.synder.cruise.security.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.security.DemoAccountRefusal
import com.synder.cruise.security.asDemoAccount
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Role
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.repository.UserProjectTokenRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.domain.OrgMember
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.repository.OrgInvitationRepository
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.springframework.context.ApplicationEventPublisher
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder

/**
 * Who may leave as an organization's last manager: its only member, whose organization then closes — never that of an
 * organization that does not close with its last member.
 */
class MembershipRemovalServiceTest {
    private val organizations = mock(OrganizationRepository::class.java)
    private val members = mock(OrgMemberRepository::class.java)
    private val users = mock(UserRepository::class.java)
    private val projects = mock(ProjectRepository::class.java)
    private val events = mock(ApplicationEventPublisher::class.java)

    private fun removal() =
        MembershipRemovalService(
            organizations,
            members,
            users,
            mock(DeliveryTaskRepository::class.java),
            mock(DeliveryAgentRepository::class.java),
            mock(OrgInvitationRepository::class.java),
            projects,
            events,
            mock(UserProjectTokenRepository::class.java),
        )

    @AfterEach
    fun tearDown() {
        SecurityContextHolder.clearContext()
        AuditNote.take()
    }

    @Test
    fun `the only member, its last manager, leaves and the organization closes with its live projects`() {
        val solo = organization(UUID.randomUUID())
        val (user, _) = soloManagerOf(solo, membersLeft = 1)
        val live = listOf(withId(Project(orgId = solo.id!!, key = "web", name = "Web", storageKey = "solo-web")))
        `when`(projects.findByOrgIdAndArchivedAtIsNullOrderByCreatedAtAsc(solo.id!!)).thenReturn(live)

        val left = leaving(user.email, solo) { removal().leave() }

        assertThat(left.organizationClosed).isTrue()
        assertThat(left.projectsArchived).isEqualTo(1)
        assertThat(solo.status).isEqualTo(OrganizationStatus.ARCHIVED)
        assertThat(solo.statusReason).isEqualTo("Closed by its last member")
        assertThat(solo.statusChangedBy).isEqualTo(user.id)
        assertThat(solo.statusChangedAt).isNotNull()
        assertThat(live.single().archivedAt).isEqualTo(solo.statusChangedAt)
        assertThat(live.single().archivedBy).isEqualTo(user.id)
        verify(events).publishEvent(OrganizationClosed(solo.id!!))
        assertThat(AuditNote.take()).endsWith("; they were its last member, so it is closed and its 1 project(s) archived")
    }

    @Test
    fun `the only member of an organization that does not close with its last member stays its last manager`() {
        val kept = organization(UUID.randomUUID(), closesWithLastMember = false)
        val (user, _) = soloManagerOf(kept, membersLeft = 1)

        assertThatThrownBy { leaving(user.email, kept) { removal().leave() } }
            .isInstanceOfSatisfying(MembershipRefusal::class.java) { assertThat(it.code).isEqualTo(MembershipRefusal.LAST_MANAGER) }
        assertThat(kept.status).isEqualTo(OrganizationStatus.ACTIVE)
        verify(members, never()).flush()
    }

    @Test
    fun `the last manager of an organization with other members is refused, as before`() {
        val acme = organization(UUID.randomUUID())
        val (user, _) = soloManagerOf(acme, membersLeft = 3)

        assertThatThrownBy { leaving(user.email, acme) { removal().leave() } }
            .isInstanceOfSatisfying(MembershipRefusal::class.java) { assertThat(it.code).isEqualTo(MembershipRefusal.LAST_MANAGER) }
        assertThat(acme.status).isEqualTo(OrganizationStatus.ACTIVE)
    }

    private fun organization(
        id: UUID,
        closesWithLastMember: Boolean = true,
    ): Organization {
        val organization =
            Organization(slug = "org-$id", name = "Org", status = OrganizationStatus.ACTIVE, closesWithLastMember = closesWithLastMember)
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(organization, id)
        `when`(organizations.findByIdForUpdate(id)).thenReturn(organization)
        return organization
    }

    /** [organization]'s one enabled manager, with [membersLeft] members counting them. */
    private fun soloManagerOf(
        organization: Organization,
        membersLeft: Long,
    ): Pair<User, OrgMember> {
        val user = withId(User(email = "solo-${organization.id}@acme.example", authProvider = AuthProvider.GOOGLE))
        val manager = Role(name = Roles.MANAGER)
        val member = withId(OrgMember(orgId = organization.id!!, userId = user.id!!, role = manager))
        `when`(users.findByEmail(user.email)).thenReturn(user)
        `when`(members.findByOrgIdAndUserId(organization.id!!, user.id!!)).thenReturn(member)
        `when`(members.countByOrgId(organization.id!!)).thenReturn(membersLeft)
        `when`(members.countEnabledByOrgIdAndRoleName(organization.id!!, Roles.MANAGER)).thenReturn(1L)
        return user to member
    }

    /** [block] as [email]'s request in [organization], no project named. */
    private fun <T> leaving(
        email: String,
        organization: Organization,
        block: () -> T,
    ): T {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken(email, null, listOf(SimpleGrantedAuthority("ROLE_${Roles.USER}")))
        return TenantContext.run(Tenant(organization.id!!, projectId = null), block)
    }

    private fun <T : BaseEntity> withId(entity: T): T =
        entity.also {
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
                .set(it, UUID.randomUUID())
        }

    /** The second line behind the request check: whatever path reaches the service, a demo account stays. */
    @Test
    fun `a demo account never leaves its organization`() {
        assertThatThrownBy { asDemoAccount { removal().leave() } }.isInstanceOf(DemoAccountRefusal::class.java)
        verifyNoInteractions(members, organizations, users)
    }
}
