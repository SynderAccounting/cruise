package com.synder.cruise.security.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.security.DemoAccountRefusal
import com.synder.cruise.security.asDemoAccount
import com.synder.cruise.security.domain.Role
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.dto.ProfileResponse
import com.synder.cruise.security.dto.RoleProjectResponse
import com.synder.cruise.security.dto.UpdateProfileRequest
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
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mock
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

/**
 * What a person may change about their own account — their name — and the roles the profile reports: a member's in the
 * project open, and platform roles alone for someone in no organization, whose requests run as nobody.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class UserProfileServiceTest {
    @Mock lateinit var userRepository: UserRepository

    @Mock lateinit var members: OrgMemberRepository

    @Mock lateinit var projectMembers: ProjectMemberRepository

    /** Whose GitHub tokens are saved, per project, as [projectTokens] says. */
    @Mock lateinit var userTokenService: UserTokenService

    @Mock lateinit var projects: ProjectRepository

    @Mock lateinit var organizations: OrganizationRepository

    /** The projects each address saved a GitHub token for. */
    private val projectTokens = mutableMapOf<String, MutableSet<UUID>>()

    private lateinit var userProfileService: UserProfileService

    private val orgId = UUID.randomUUID()
    private val projectId = UUID.randomUUID()
    private val project = Tenant(orgId, projectId, "web")

    @BeforeEach
    fun setUp() {
        userProfileService = UserProfileService(userRepository, members, projectMembers, userTokenService, projects, organizations)
        `when`(userTokenService.hasGithubTokenFor(anyString(), any())).thenAnswer {
            it.arguments[1] in projectTokens[it.arguments[0] as String].orEmpty()
        }
        val acme = withId(Organization(slug = "acme", name = "Acme", status = OrganizationStatus.ACTIVE), orgId)
        `when`(organizations.findById(orgId)).thenReturn(Optional.of(acme))
        `when`(
            projects.findById(projectId),
        ).thenReturn(Optional.of(withId(Project(orgId = orgId, key = "web", name = "Web", storageKey = "web"), projectId)))
        `when`(userRepository.save(org.mockito.ArgumentMatchers.any(User::class.java))).thenAnswer { it.arguments[0] }
    }

    /** [entity] as the database holds it: with an id — [id] when given. */
    private fun <T : BaseEntity> withId(
        entity: T,
        id: UUID = UUID.randomUUID(),
    ): T =
        entity.also {
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
                .set(it, id)
        }

    /** Kate saved a GitHub token for [project]. */
    private fun tokenFor(project: UUID) {
        projectTokens.getOrPut("kate@acme.example") { mutableSetOf() } += project
    }

    /** Kate's account with [platformRoles], in no organization. */
    private fun outsider(vararg platformRoles: String): User {
        val u = withId(User(email = "kate@acme.example", firstName = "Kate"))
        platformRoles.forEach { u.roles.add(Role(name = it)) }
        `when`(userRepository.findByEmail("kate@acme.example")).thenReturn(u)
        return u
    }

    /**
     * Kate as a member of the organization, with [platformRoles] on her account and [inProject] in the open project — and a
     * GitHub token saved for it when [projectToken].
     */
    private fun member(
        vararg platformRoles: String,
        inProject: Set<String> = emptySet(),
        projectToken: Boolean = false,
    ): ProjectMember {
        if (projectToken) tokenFor(projectId)
        val u = withId(User(email = "kate@acme.example", firstName = "Kate"))
        platformRoles.forEach { u.roles.add(Role(name = it)) }
        `when`(userRepository.findByEmail("kate@acme.example")).thenReturn(u)
        val membership = withId(OrgMember(orgId = orgId, userId = u.id!!))
        `when`(members.findAllByUserIdOrderByCreatedAtAscIdAsc(u.id!!)).thenReturn(listOf(membership))
        val access = ProjectMember(projectId = projectId, memberId = membership.id!!)
        inProject.forEach { access.roles.add(Role(name = it)) }
        `when`(projectMembers.findByProjectIdAndMemberId(projectId, membership.id!!)).thenReturn(access)
        return access
    }

    private fun profile(): ProfileResponse = TenantContext.run(project) { userProfileService.getProfile("kate@acme.example") }

    @Test
    fun `the profile reports the account, its roles in the open project, and that project with whether its token is saved`() {
        member(Roles.USER, inProject = setOf(Roles.DEVELOPER), projectToken = true)

        val profile = profile()

        assertThat(profile.email).isEqualTo("kate@acme.example")
        assertThat(profile.roles).containsExactlyInAnyOrder(Roles.USER, Roles.DEVELOPER)
        assertThat(profile.roleProject).isEqualTo(
            RoleProjectResponse(
                id = projectId.toString(),
                key = "web",
                name = "Web",
                organizationId = orgId.toString(),
                organizationName = "Acme",
                hasGithubToken = true,
            ),
        )
    }

    @Test
    fun `the profile says when no token is saved for the open project, and names no project outside an organization`() {
        member(Roles.USER, inProject = setOf(Roles.QA))
        tokenFor(UUID.randomUUID())

        assertThat(profile().roleProject?.hasGithubToken).describedAs("a token of another project's").isFalse()
        assertThat(userProfileService.getProfile("kate@acme.example").roleProject).describedAs("no tenant").isNull()
    }

    @Test
    fun `a name change alone leaves the roles as they were`() {
        member(Roles.USER, inProject = setOf(Roles.QA))

        val profile =
            TenantContext.run(
                project,
            ) { userProfileService.updateProfile("kate@acme.example", UpdateProfileRequest(firstName = "Katherine")) }

        assertThat(profile.firstName).isEqualTo("Katherine")
        assertThat(profile.roles).containsExactlyInAnyOrder(Roles.USER, Roles.QA)
    }

    /** The audit row says what changed — never the whole profile, which named the person's email and every role they hold. */
    @Test
    fun `the audit row of a save names what changed`() {
        member(Roles.USER, inProject = setOf(Roles.QA), projectToken = true)

        TenantContext.run(
            project,
        ) { userProfileService.updateProfile("kate@acme.example", UpdateProfileRequest(firstName = "Katherine", lastName = "Lee")) }
        assertThat(AuditNote.take()).isEqualTo("Own profile: name Kate → Katherine Lee")

        TenantContext.run(project) { userProfileService.updateProfile("kate@acme.example", UpdateProfileRequest(firstName = "Katherine")) }
        assertThat(AuditNote.take()).describedAs("the name already held").isEqualTo("Own profile saved, nothing changed")
    }

    /**
     * A person in no organization runs as nobody, with platform roles alone — so the profile reports what their requests
     * hold, not their account's old rows.
     */
    @Test
    fun `the profile of someone in no organization reports platform roles only`() {
        outsider(Roles.USER, Roles.DEVELOPER)

        assertThat(userProfileService.getProfile("kate@acme.example").roles).containsExactly(Roles.USER)
    }

    /** The second line behind the request check: whatever path reaches the service, a demo account's profile stays. */
    @Test
    fun `a demo account's profile is never changed`() {
        assertThatThrownBy {
            asDemoAccount("kate@acme.example") {
                userProfileService.updateProfile("kate@acme.example", UpdateProfileRequest(firstName = "Mallory"))
            }
        }.isInstanceOf(DemoAccountRefusal::class.java)
        verifyNoInteractions(userRepository)
    }
}
