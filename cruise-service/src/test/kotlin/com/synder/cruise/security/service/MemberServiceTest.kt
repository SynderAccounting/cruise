package com.synder.cruise.security.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Role
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.dto.OrgRole
import com.synder.cruise.security.dto.ProjectAccessChange
import com.synder.cruise.security.dto.UpdateMemberRequest
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.shared.exception.NotFoundException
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
import java.time.Instant
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyCollection
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mock
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import org.springframework.context.ApplicationEventPublisher
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder

/**
 * The Members page's rules, against repositories that hold Acme's people in memory: what the list shows, and that a
 * change is checked whole before any of it is written.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MemberServiceTest {
    @Mock lateinit var users: UserRepository

    @Mock lateinit var roles: RoleRepository

    @Mock lateinit var organizations: OrganizationRepository

    @Mock lateinit var members: OrgMemberRepository

    @Mock lateinit var projects: ProjectRepository

    @Mock lateinit var projectMembers: ProjectMemberRepository

    @Mock lateinit var events: ApplicationEventPublisher

    private lateinit var memberService: MemberService

    /** Whose GitHub tokens are saved for which project: none, unless a test says. */
    private val tokens = mock(UserTokenService::class.java)

    private val acme = withId(Organization(slug = "acme", name = "Acme", status = OrganizationStatus.ACTIVE))
    private val web = withId(Project(orgId = acme.id!!, key = "web", name = "Web", storageKey = "acme-web"))
    private val api = withId(Project(orgId = acme.id!!, key = "api", name = "API", storageKey = "acme-api"))

    /** What the repositories answer from: accounts by email, memberships by user id, and the access rows. */
    private val accounts = linkedMapOf<String, User>()
    private val memberships = linkedMapOf<UUID, OrgMember>()
    private val rows = mutableListOf<ProjectMember>()
    private val saved = mutableListOf<ProjectMember>()
    private val deleted = mutableListOf<ProjectMember>()

    @BeforeEach
    fun setUp() {
        memberService = memberService()
        `when`(organizations.findByIdForUpdate(acme.id!!)).thenReturn(acme)
        `when`(projects.findByOrgIdAndArchivedAtIsNullOrderByCreatedAtAsc(acme.id!!)).thenReturn(listOf(web, api))
        `when`(roles.findByName(anyString())).thenAnswer { Role(name = it.arguments[0] as String) }
        `when`(users.findById(any(UUID::class.java))).thenAnswer { call ->
            Optional.ofNullable(accounts.values.firstOrNull { it.id == call.arguments[0] })
        }
        `when`(users.findByEmail(anyString())).thenAnswer { accounts[it.arguments[0] as String] }
        `when`(users.existsByEmail(anyString())).thenAnswer { accounts.containsKey(it.arguments[0] as String) }
        `when`(users.findWithRolesByIdIn(anyCollection())).thenAnswer { accounts.values.toList() }
        `when`(users.save(any(User::class.java))).thenAnswer { call ->
            withId(call.arguments[0] as User).also { accounts[it.email] = it }
        }
        `when`(members.findByOrgIdAndUserId(anyUuid(), anyUuid())).thenAnswer { call ->
            memberships[call.arguments[1] as UUID]?.takeIf { it.orgId == call.arguments[0] }
        }
        `when`(members.existsByOrgIdAndUserId(anyUuid(), anyUuid())).thenAnswer { call ->
            memberships[call.arguments[1] as UUID]?.orgId == call.arguments[0]
        }
        `when`(users.lockById(anyUuid())).thenAnswer { call -> accounts.values.firstOrNull { it.id == call.arguments[0] }?.id }
        `when`(members.findByOrgId(acme.id!!)).thenAnswer { memberships.values.filter { it.orgId == acme.id } }
        `when`(members.save(any(OrgMember::class.java))).thenAnswer { call ->
            withId(call.arguments[0] as OrgMember).also { memberships[it.userId] = it }
        }
        `when`(members.countEnabledByOrgIdAndRoleName(acme.id!!, Roles.MANAGER)).thenAnswer { enabledManagers() }
        `when`(users.findPerson(anyUuid())).thenAnswer { call -> accounts.values.firstOrNull { it.id == call.arguments[0] }?.let(::personRow) }
        `when`(users.countEnabledByRoleName(Roles.ADMIN)).thenAnswer {
            accounts.values.count { user -> user.enabled && user.roles.any { it.name == Roles.ADMIN } }.toLong()
        }
        `when`(projectMembers.findWithRoles(anyUuid(), anyCollection())).thenAnswer { call ->
            rows.filter { it.memberId == call.arguments[0] }
        }
        `when`(projectMembers.findWithRolesByMemberIdIn(anyCollection(), anyCollection())).thenAnswer { rows.toList() }
        `when`(projectMembers.save(any(ProjectMember::class.java))).thenAnswer { call ->
            withId(call.arguments[0] as ProjectMember).also { row ->
                if (rows.none { it === row }) rows += row
                saved += row
            }
        }
        doAnswer { call ->
            val row = call.arguments[0] as ProjectMember
            rows.remove(row)
            deleted += row
            null
        }.`when`(projectMembers).delete(any(ProjectMember::class.java))
    }

    private fun memberService(): MemberService =
        MemberService(
            users,
            roles,
            organizations,
            members,
            projects,
            projectMembers,
            events,
            mock(UserIdentitiesService::class.java),
            ProjectAccessWrites(projectMembers, roles),
            tokens,
        )

    @AfterEach
    fun tearDown() {
        SecurityContextHolder.clearContext()
        AuditNote.take()
    }

    @Test
    fun `the list shows each person's access per project in a fixed number of reads, and whom the caller may cut off`() {
        val boss = person(BOSS, "Bea Boss", manager = true)
        person(DEV, "Dana Lee", access = mapOf(web to listOf(Roles.DEVELOPER)))
        val ada =
            person(
                ADA,
                "Ada Admin",
                platformAdmin = true,
                access = mapOf(web to listOf(Roles.QA), api to listOf(Roles.QA, Roles.LEAD)),
            )
        // A token is one project's: Ada saved one for api alone; the manager one for web, where she holds no access row.
        `when`(tokens.projectTokensOf(anyCollection(), anyCollection()))
            .thenReturn(mapOf(ada.id!! to setOf(api.id!!), boss.id!! to setOf(web.id!!)))

        val listed = asBoss { memberService.list() }

        assertThat(listed.projects.map { it.key }).containsExactly("web", "api")
        assertThat(listed.members.map { it.email }).describedAs("by name").containsExactly(ADA, BOSS, DEV)
        val people = listed.members.associateBy { it.email }
        assertThat(people.getValue(BOSS).orgRole).isEqualTo(OrgRole.MANAGER)
        assertThat(people.getValue(DEV).projects.map { it.projectId to it.roles }).containsExactly(web.id.toString() to listOf(Roles.DEVELOPER))
        assertThat(people.getValue(ADA).projects.map { it.roles }).containsExactly(listOf(Roles.QA), listOf(Roles.LEAD, Roles.QA))
        assertThat(people.getValue(ADA).projects.map { it.hasGithubToken }).describedAs("web, then api").containsExactly(false, true)
        assertThat(people.getValue(ADA).githubTokenProjectIds).containsExactly(api.id.toString())
        assertThat(people.getValue(BOSS).projects).describedAs("a manager with no access row").isEmpty()
        assertThat(people.getValue(BOSS).githubTokenProjectIds).describedAs("her token is reported all the same").containsExactly(web.id.toString())
        assertThat(people.getValue(BOSS).canDisable).describedAs("not their own account").isFalse()
        assertThat(people.getValue(ADA).canDisable).describedAs("a platform admin's, to a manager who is not one").isFalse()
        assertThat(people.getValue(DEV).canDisable).isTrue()
        assertThat(people.getValue(BOSS).canRemove).describedAs("not themselves: they leave").isFalse()
        assertThat(people.getValue(ADA).canRemove).describedAs("a platform admin, by a manager who is not one").isFalse()
        assertThat(people.getValue(DEV).canRemove).isTrue()
        verify(users, times(1)).findWithRolesByIdIn(anyCollection())
        verify(projectMembers, times(1)).findWithRolesByMemberIdIn(anyCollection(), anyCollection())
        verify(users, never()).findById(any(UUID::class.java))
        verify(projectMembers, never()).findWithRoles(anyUuid(), anyCollection())
    }

    @Test
    fun `a platform admin may remove a platform admin, and nobody themselves`() {
        person(BOSS, "Bea Boss", manager = true)
        person(ADA, "Ada Admin", platformAdmin = true)
        person(DEV, "Dana Lee")

        val people =
            asCaller(BOSS, Roles.USER, Roles.MANAGER, Roles.ADMIN) { memberService.list() }.members.associateBy { it.email }

        assertThat(people.getValue(ADA).canRemove).isTrue()
        assertThat(people.getValue(DEV).canRemove).isTrue()
        assertThat(people.getValue(BOSS).canRemove).isFalse()
    }

    @Test
    fun `a change refused by a guard writes nothing, not even its allowed parts`() {
        val boss = person(BOSS, "Bea Boss", manager = true)
        val change =
            UpdateMemberRequest(
                firstName = "Renamed",
                orgRole = OrgRole.MEMBER,
                projects = listOf(ProjectAccessChange(web.id!!, access = true, roles = listOf(Roles.LEAD))),
            )

        assertThatThrownBy { asCaller("other@acme.example", Roles.MANAGER) { memberService.update(boss.id!!, change) } }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("only enabled manager")

        assertThat(boss.firstName).isEqualTo("Bea")
        assertThat(memberOf(boss).isManager).isTrue()
        assertThat(saved).isEmpty()
        verify(users, never()).save(any(User::class.java))
        verify(members, never()).save(any(OrgMember::class.java))
        assertThat(AuditNote.take()).isNull()
    }

    @Test
    fun `an unknown role, a foreign project or a project listed twice refuses the whole change`() {
        person(BOSS, "Bea Boss", manager = true)
        val dev = person(DEV, "Dana Lee", access = mapOf(web to listOf(Roles.DEVELOPER)))
        val asAdmin = ProjectAccessChange(api.id!!, access = true, roles = listOf(Roles.ADMIN))

        assertThatThrownBy { asBoss { memberService.update(dev.id!!, UpdateMemberRequest(firstName = "Renamed", projects = listOf(asAdmin))) } }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage("Role 'ADMIN' is not a project role — PROJECT_MANAGER, LEAD, DEVELOPER, QA or PRODUCT_OWNER")
        assertThatThrownBy {
            asBoss { memberService.update(dev.id!!, UpdateMemberRequest(projects = listOf(ProjectAccessChange(UUID.randomUUID(), access = false)))) }
        }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("is not a live project of this organization")
        val twice = listOf(ProjectAccessChange(web.id!!, access = false), ProjectAccessChange(web.id!!, access = true))
        assertThatThrownBy { asBoss { memberService.update(dev.id!!, UpdateMemberRequest(projects = twice)) } }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("is listed more than once")

        assertThat(dev.firstName).isEqualTo("Dana")
        assertThat(saved).isEmpty()
        assertThat(deleted).isEmpty()
    }

    @Test
    fun `access false takes the project away, and access true with no roles gives it with none`() {
        person(BOSS, "Bea Boss", manager = true)
        val dev = person(DEV, "Dana Lee", access = mapOf(web to listOf(Roles.DEVELOPER)))
        val change =
            UpdateMemberRequest(projects = listOf(ProjectAccessChange(web.id!!, access = false), ProjectAccessChange(api.id!!, access = true)))

        val updated = asBoss { memberService.update(dev.id!!, change) }

        assertThat(deleted.map { it.projectId }).containsExactly(web.id)
        assertThat(saved.single().projectId).isEqualTo(api.id)
        assertThat(saved.single().roles).isEmpty()
        assertThat(updated.projects.map { it.projectId to it.roles }).containsExactly(api.id.toString() to emptyList<String>())
        assertThat(AuditNote.take()).isEqualTo("Dana Lee: Web: access removed; API: access with no role")
    }

    @Test
    fun `a project's roles become exactly the ones asked for`() {
        person(BOSS, "Bea Boss", manager = true)
        val dev = person(DEV, "Dana Lee", access = mapOf(web to listOf(Roles.DEVELOPER)))
        val change = UpdateMemberRequest(projects = listOf(ProjectAccessChange(web.id!!, access = true, roles = listOf(Roles.QA, Roles.LEAD))))

        asBoss { memberService.update(dev.id!!, change) }

        assertThat(rows.single { it.memberId == memberOf(dev).id }.roles.map { it.name }).containsExactlyInAnyOrder(Roles.QA, Roles.LEAD)
        assertThat(AuditNote.take()).isEqualTo("Dana Lee: Web +LEAD +QA −DEVELOPER")
    }

    @Test
    fun `the last enabled manager can be neither made a member nor disabled, and a disabled manager does not count`() {
        val boss = person(BOSS, "Bea Boss", manager = true)
        person("old@acme.example", "Old Boss", manager = true, enabled = false)

        listOf(UpdateMemberRequest(orgRole = OrgRole.MEMBER), UpdateMemberRequest(enabled = false)).forEach { change ->
            assertThatThrownBy { asCaller("other@acme.example", Roles.MANAGER) { memberService.update(boss.id!!, change) } }
                .describedAs(change.toString())
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessage("$BOSS is the organization's only enabled manager — make someone else a manager first")
        }
        assertThat(memberOf(boss).isManager).isTrue()
        assertThat(boss.enabled).isTrue()
    }

    @Test
    fun `a manager steps down while another enabled manager is left, counted after the organization's row is locked`() {
        person(BOSS, "Bea Boss", manager = true)
        val deputy = person(DEB, "Deb Deputy", manager = true)

        val updated = asBoss { memberService.update(deputy.id!!, UpdateMemberRequest(orgRole = OrgRole.MEMBER)) }

        assertThat(updated.orgRole).isEqualTo(OrgRole.MEMBER)
        assertThat(memberOf(deputy).isManager).isFalse()
        val order = inOrder(organizations, users, members)
        order.verify(organizations).findByIdForUpdate(acme.id!!)
        order.verify(users).lockById(deputy.id!!)
        order.verify(members).countEnabledByOrgIdAndRoleName(acme.id!!, Roles.MANAGER)
        assertThat(AuditNote.take()).isEqualTo("Deb Deputy: Manager → Member")
    }

    @Test
    fun `nobody disables their own account`() {
        val boss = person(BOSS, "Bea Boss", manager = true)
        person(DEB, "Deb Deputy", manager = true)

        assertThatThrownBy { asBoss { memberService.update(boss.id!!, UpdateMemberRequest(enabled = false)) } }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage("You cannot disable your own account")
        verify(users, never()).delete(any(User::class.java))
    }

    @Test
    fun `a platform admin's account is disabled only by a platform admin`() {
        person(BOSS, "Bea Boss", manager = true, platformAdmin = true)
        val admin = person(ADA, "Ada Admin", platformAdmin = true)

        assertThatThrownBy { asBoss { memberService.update(admin.id!!, UpdateMemberRequest(enabled = false)) } }
            .isInstanceOf(AccessDeniedException::class.java)
            .hasMessage("Only a platform admin may disable a platform admin's account")
        assertThat(admin.enabled).isTrue()

        asCaller(BOSS, Roles.USER, Roles.MANAGER, Roles.ADMIN) { memberService.update(admin.id!!, UpdateMemberRequest(enabled = false)) }
        assertThat(admin.enabled).isFalse()
    }

    /**
     * The admin panel's guard holds here too: the ADMIN role's row is taken before the organization's — the
     * order People's actions take them — and the last enabled platform admin is not disabled. Bea's own ADMIN role went
     * meanwhile, so Ada is the last.
     */
    @Test
    fun `the last enabled platform admin is not disabled here, counted under the ADMIN role's row taken first`() {
        person(BOSS, "Bea Boss", manager = true)
        val admin = person(ADA, "Ada Admin", manager = true, platformAdmin = true)

        assertThatThrownBy { asAdminBoss { memberService.update(admin.id!!, UpdateMemberRequest(enabled = false)) } }
            .isInstanceOfSatisfying(AdminRefusal::class.java) {
                assertThat(it.code).isEqualTo(AdminRefusal.LAST_ADMIN)
                assertThat(it.message).isEqualTo("The last platform admin can't be disabled.")
            }
        assertThat(admin.enabled).isTrue()
        val order = inOrder(roles, organizations)
        order.verify(roles).lockByName(Roles.ADMIN)
        order.verify(organizations).findByIdForUpdate(acme.id!!)

        person("cy@acme.example", "Cy Admin", platformAdmin = true)
        asAdminBoss { memberService.update(admin.id!!, UpdateMemberRequest(enabled = false)) }
        assertThat(admin.enabled).describedAs("another enabled platform admin is left").isFalse()
    }

    @Test
    fun `disabling someone who is no platform admin takes no ADMIN role's row`() {
        person(BOSS, "Bea Boss", manager = true)
        val dev = person("dev@acme.example", "Dev Eloper")

        asBoss { memberService.update(dev.id!!, UpdateMemberRequest(enabled = false)) }

        assertThat(dev.enabled).isFalse()
        verify(roles, never()).lockByName(anyString())
    }

    @Test
    fun `a disabled platform admin's account is re-enabled only by a platform admin`() {
        person(BOSS, "Bea Boss", manager = true)
        val admin = person(ADA, "Ada Admin", platformAdmin = true, enabled = false)

        assertThatThrownBy { asBoss { memberService.update(admin.id!!, UpdateMemberRequest(enabled = true)) } }
            .isInstanceOf(AccessDeniedException::class.java)
            .hasMessage("Only a platform admin may enable a platform admin's account")
        assertThat(admin.enabled).isFalse()
        verify(users, never()).save(any(User::class.java))

        asCaller(BOSS, Roles.USER, Roles.MANAGER, Roles.ADMIN) { memberService.update(admin.id!!, UpdateMemberRequest(enabled = true)) }
        assertThat(admin.enabled).isTrue()
    }

    @Test
    fun `sending the enabled platform admin's current value back is never refused`() {
        person(BOSS, "Bea Boss", manager = true)
        val admin = person(ADA, "Ada Admin", platformAdmin = true)

        asBoss { memberService.update(admin.id!!, UpdateMemberRequest(enabled = true)) }

        assertThat(admin.enabled).isTrue()
    }

    @Test
    fun `a person of another organization is not found`() {
        person(BOSS, "Bea Boss", manager = true)
        val stranger = withId(User(email = "otto@globex.example", authProvider = AuthProvider.GOOGLE))
        accounts[stranger.email] = stranger
        memberships[stranger.id!!] = withId(OrgMember(orgId = UUID.randomUUID(), userId = stranger.id!!))

        assertThatThrownBy { asBoss { memberService.update(stranger.id!!, UpdateMemberRequest(orgRole = OrgRole.MANAGER, enabled = false)) } }
            .isInstanceOf(NotFoundException::class.java)
        verify(organizations, never()).findByIdForUpdate(anyUuid())
        verify(users, never()).lockById(anyUuid())
        verify(roles, never()).lockByName(anyString())
    }

    @Test
    fun `with no organization open, the members page is refused`() {
        assertThatThrownBy { memberService.list() }.isInstanceOf(AccessDeniedException::class.java)
        assertThatThrownBy { TenantContext.run(Tenant.PLATFORM) { memberService.list() } }.isInstanceOf(AccessDeniedException::class.java)
    }

    @Test
    fun `taking a project, MANAGER or the account away announces that the person may have lost access`() {
        person(BOSS, "Bea Boss", manager = true)
        val deputy = person(DEB, "Deb Deputy", manager = true)
        val dev = person(DEV, "Dana Lee", access = mapOf(web to listOf(Roles.DEVELOPER)))

        asBoss { memberService.update(dev.id!!, UpdateMemberRequest(projects = listOf(ProjectAccessChange(web.id!!, access = false)))) }
        asBoss { memberService.update(deputy.id!!, UpdateMemberRequest(orgRole = OrgRole.MEMBER)) }
        asBoss { memberService.update(dev.id!!, UpdateMemberRequest(enabled = false)) }

        verify(events, times(2)).publishEvent(MemberAccessLost(DEV))
        verify(events).publishEvent(MemberAccessLost(DEB))
    }

    @Test
    fun `a change that takes nothing away announces nothing`() {
        person(BOSS, "Bea Boss", manager = true)
        val dev = person(DEV, "Dana Lee")

        asBoss {
            memberService.update(
                dev.id!!,
                UpdateMemberRequest(firstName = "Dee", projects = listOf(ProjectAccessChange(api.id!!, access = true))),
            )
        }

        verifyNoInteractions(events)
    }

    /** One of Acme's people: an account named [name], a membership, and access to [access]'s projects with their roles. */
    private fun person(
        email: String,
        name: String,
        manager: Boolean = false,
        enabled: Boolean = true,
        platformAdmin: Boolean = false,
        access: Map<Project, List<String>> = emptyMap(),
    ): User {
        val user =
            withId(
                User(
                    email = email,
                    firstName = name.substringBefore(' '),
                    lastName = name.substringAfter(' '),
                    enabled = enabled,
                    authProvider = AuthProvider.GOOGLE,
                ),
            )
        user.roles += Role(name = Roles.USER)
        if (platformAdmin) user.roles += Role(name = Roles.ADMIN)
        val member = withId(OrgMember(orgId = acme.id!!, userId = user.id!!, role = if (manager) Role(name = Roles.MANAGER) else null))
        accounts[email] = user
        memberships[user.id!!] = member
        access.forEach { (project, names) ->
            rows += withId(ProjectMember(projectId = project.id!!, memberId = member.id!!, roles = names.map { Role(name = it) }.toMutableSet()))
        }
        return user
    }

    private fun memberOf(user: User): OrgMember = memberships.getValue(user.id!!)

    /** [user] as the People list's statement reads it: whether it is a platform admin, nothing else asked here. */
    private fun personRow(user: User): UserRepository.PersonRow {
        val admin = user.roles.any { it.name == Roles.ADMIN }
        return mock(UserRepository.PersonRow::class.java) { call -> if (call.method.name == "getPlatformAdmin") admin else null }
    }

    private fun enabledManagers(): Long =
        memberships.values
            .filter { it.orgId == acme.id && it.isManager }
            .count { member -> accounts.values.single { it.id == member.userId }.enabled }
            .toLong()

    /** [block] as a request of [email]'s holding [rights] would run it, in Acme with no project named. */
    private fun <T> asCaller(
        email: String,
        vararg rights: String,
        block: () -> T,
    ): T {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken(email, null, rights.map { SimpleGrantedAuthority("ROLE_$it") })
        return TenantContext.run(Tenant(acme.id!!, projectId = null), block)
    }

    /** Bea, Acme's manager, who is not a platform admin. */
    private fun <T> asBoss(block: () -> T): T = asCaller(BOSS, Roles.USER, Roles.MANAGER, block = block)

    /** Bea as a platform admin too: the one who may delete an account. */
    private fun <T> asAdminBoss(block: () -> T): T = asCaller(BOSS, Roles.USER, Roles.MANAGER, Roles.ADMIN, block = block)

    /** Mockito's matcher for a Kotlin parameter that may not be null: `any()` alone answers null, which Kotlin refuses. */
    private fun anyUuid(): UUID = any(UUID::class.java) ?: UUID(0L, 0L)

    private fun anyInstant(): Instant = any(Instant::class.java) ?: Instant.EPOCH

    private fun eqUuid(value: UUID): UUID = ArgumentMatchers.eq(value) ?: value

    private fun eqString(value: String): String = ArgumentMatchers.eq(value) ?: value

    private fun <T : Any> withId(entity: T): T {
        val field = BaseEntity::class.java.getDeclaredField("id").apply { isAccessible = true }
        if (field.get(entity) == null) field.set(entity, UUID.randomUUID())
        return entity
    }

    private companion object {
        const val BOSS = "bea@acme.example"
        const val DEB = "deb@acme.example"
        const val DEV = "dana@acme.example"
        const val ADA = "ada@acme.example"
    }
}
