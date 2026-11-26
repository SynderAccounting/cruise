package com.synder.cruise.security.service

import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Role
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.dto.ProjectPersonChange
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.domain.OrgMember
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.domain.ProjectMember
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.Optional
import java.util.UUID
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.context.ApplicationEventPublisher
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder

/** A change on a project's People page that takes a project or a role away closes the person's live sessions — a Lead's too. */
class ProjectPeopleServiceTest {
    private val orgId = UUID.randomUUID()
    private val web = withId(Project(orgId = orgId, key = "web", name = "Web", storageKey = "acme-web"))
    private val otto = withId(User(email = "otto@acme.example", authProvider = AuthProvider.GOOGLE, roles = mutableSetOf()))
    private val member = withId(OrgMember(orgId = orgId, userId = otto.id!!))

    private val users = mock(UserRepository::class.java)
    private val organizations = mock(OrganizationRepository::class.java)
    private val members = mock(OrgMemberRepository::class.java)
    private val projects = mock(ProjectRepository::class.java)
    private val projectMembers = mock(ProjectMemberRepository::class.java)
    private val roles = mock(RoleRepository::class.java)
    private val events = mock(ApplicationEventPublisher::class.java)
    private val service =
        ProjectPeopleService(
            users,
            organizations,
            members,
            projects,
            projectMembers,
            ProjectAccessWrites(projectMembers, roles),
            events,
            mock(UserTokenService::class.java),
        )

    init {
        val acme = withId(Organization(slug = "acme", name = "Acme", status = OrganizationStatus.ACTIVE), orgId)
        `when`(organizations.findByIdForUpdate(orgId)).thenReturn(acme)
        `when`(projects.findById(web.id!!)).thenReturn(Optional.of(web))
        `when`(users.findById(otto.id!!)).thenReturn(Optional.of(otto))
        `when`(members.findByOrgIdAndUserId(orgId, otto.id!!)).thenReturn(member)
        `when`(roles.findByName("LEAD")).thenReturn(Role(name = "LEAD"))
        // Otto holds web as LEAD.
        `when`(projectMembers.findWithRoles(member.id!!, listOf(web.id!!)))
            .thenReturn(listOf(ProjectMember(projectId = web.id!!, memberId = member.id!!, roles = mutableSetOf(Role(name = "LEAD")))))
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("pia@acme.example", null, listOf(SimpleGrantedAuthority("ROLE_PROJECT_MANAGER")))
    }

    @AfterEach
    fun signOut() = SecurityContextHolder.clearContext()

    @Test
    fun `taking access away announces it`() {
        TenantContext.run(Tenant(orgId, web.id)) { service.update(otto.id!!, ProjectPersonChange(access = false)) }

        verify(events).publishEvent(MemberAccessLost(otto.email))
    }

    @Test
    fun `taking a role away announces it`() {
        TenantContext.run(Tenant(orgId, web.id)) { service.update(otto.id!!, ProjectPersonChange(access = true, roles = emptyList())) }

        verify(events).publishEvent(MemberAccessLost(otto.email))
    }

    @Test
    fun `a change that takes nothing away announces nothing`() {
        TenantContext.run(Tenant(orgId, web.id)) { service.update(otto.id!!, ProjectPersonChange(access = true, roles = listOf("LEAD"))) }

        verify(events, never()).publishEvent(any(MemberAccessLost::class.java))
    }

    @Test
    fun `a lead taking developer away announces it`() {
        `when`(projectMembers.findWithRoles(member.id!!, listOf(web.id!!)))
            .thenReturn(
                listOf(
                    ProjectMember(projectId = web.id!!, memberId = member.id!!, roles = mutableSetOf(Role(name = "LEAD"), Role(name = "DEVELOPER"))),
                ),
            )
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("leo@acme.example", null, listOf(SimpleGrantedAuthority("ROLE_LEAD")))

        TenantContext.run(Tenant(orgId, web.id)) { service.update(otto.id!!, ProjectPersonChange(access = true, roles = listOf("LEAD"))) }

        verify(events).publishEvent(MemberAccessLost(otto.email))
    }

    private fun <T : BaseEntity> withId(
        entity: T,
        id: UUID = UUID.randomUUID(),
    ): T {
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(entity, id)
        return entity
    }
}
