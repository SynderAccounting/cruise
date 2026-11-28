package com.synder.cruise.tenancy

import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.RoleScope
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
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
import java.util.UUID
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class TenancyRepositoriesIntegrationTest {
    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var transactionManager: PlatformTransactionManager

    @Autowired lateinit var dataSource: DataSource

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private val email = "repositories-test@acme.example"
    private val otherEmail = "repositories-other@acme.example"
    private var orgId: UUID? = null
    private var otherOrgId: UUID? = null

    @AfterEach
    fun cleanUp() {
        orgId?.let(organizations::deleteById)
        otherOrgId?.let(organizations::deleteById)
        listOf(email, otherEmail).forEach { address -> users.findByEmail(address)?.let(users::delete) }
    }

    @Test
    fun `a member reaches the projects given to them, with roles in each`() {
        val org =
            organizations.save(Organization(slug = "acme-repositories-test", name = "Acme", status = OrganizationStatus.ACTIVE)).also {
                orgId =
                    it.id
            }
        val web = projects.save(Project(orgId = org.id!!, key = "web", name = "Web", storageKey = "acme-repositories-test-web"))
        projects.save(Project(orgId = org.id!!, key = "old", name = "Old", storageKey = "acme-repositories-test-old", archivedAt = Instant.now()))
        val user = users.save(User(email = email, authProvider = AuthProvider.GOOGLE))
        val member = members.save(OrgMember(orgId = org.id!!, userId = user.id!!, role = roles.findByName(Roles.MANAGER)))
        projectMembers.save(ProjectMember(projectId = web.id!!, memberId = member.id!!, roles = mutableSetOf(roles.findByName(Roles.QA)!!)))

        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(user.id!!).singleOrNull()?.isManager).isTrue()
        assertThat(projects.findByOrgIdAndArchivedAtIsNullOrderByCreatedAtAsc(org.id!!).map { it.key }).containsExactly("web")
        assertThat(
            projectMembers
                .findByMemberId(member.id!!)
                .single()
                .roles
                .map { it.name },
        ).containsExactly(Roles.QA)
        assertThat(projects.findLive(OrganizationStatus.ACTIVE).map { it.key }).contains("seed", "web").doesNotContain("old")
        assertThat(roles.findByName(Roles.MANAGER)?.scope).isEqualTo(RoleScope.ORG)
        assertThat(roles.findByName(Roles.ADMIN)?.scope).isEqualTo(RoleScope.PLATFORM)
    }

    /** The Members page's reads: accounts with their roles, everyone's access with its roles, the organization locked. */
    @Test
    fun `the members page reads accounts and access in one statement each, and locks the organization's row`() {
        val org = organizations.save(Organization(slug = "acme-repositories-batch", name = "Acme", status = OrganizationStatus.ACTIVE))
        orgId = org.id
        val web = projects.save(Project(orgId = org.id!!, key = "web", name = "Web", storageKey = "acme-repositories-batch-web"))
        val api = projects.save(Project(orgId = org.id!!, key = "api", name = "API", storageKey = "acme-repositories-batch-api"))
        val admin = users.save(User(email = email, authProvider = AuthProvider.GOOGLE, roles = mutableSetOf(role(Roles.ADMIN), role(Roles.USER))))
        val plain = users.save(User(email = otherEmail, authProvider = AuthProvider.GOOGLE))
        val first = members.save(OrgMember(orgId = org.id!!, userId = admin.id!!))
        val second = members.save(OrgMember(orgId = org.id!!, userId = plain.id!!))
        projectMembers.save(ProjectMember(projectId = web.id!!, memberId = first.id!!, roles = mutableSetOf(role(Roles.QA), role(Roles.LEAD))))
        projectMembers.save(ProjectMember(projectId = api.id!!, memberId = second.id!!))

        val people = users.findWithRolesByIdIn(listOf(admin.id!!, plain.id!!)).associateBy { it.email }
        assertThat(people.getValue(email).roles.map { it.name }).containsExactlyInAnyOrder(Roles.ADMIN, Roles.USER)
        assertThat(people.getValue(otherEmail).roles).isEmpty()
        val onWeb = projectMembers.findWithRolesByMemberIdIn(listOf(first.id!!, second.id!!), listOf(web.id!!))
        assertThat(onWeb.map { it.memberId to it.roles.map { r -> r.name }.toSet() }).containsExactly(first.id!! to setOf(Roles.QA, Roles.LEAD))
        val locked = TransactionTemplate(transactionManager).execute { organizations.findByIdForUpdate(org.id!!)?.slug }
        assertThat(locked).isEqualTo("acme-repositories-batch")
    }

    /**
     * One person in two organizations — a manager of the newer one. Each read
     * by person answers every membership, oldest first; the reads by organization answer that organization's alone.
     */
    @Test
    fun `a person's memberships are read oldest first, each with its organization`() {
        val older = organizations.save(Organization(slug = "acme-repositories-older", name = "Acme", status = OrganizationStatus.ACTIVE))
        val newer = organizations.save(Organization(slug = "org-b-repositories-newer", name = "Org B", status = OrganizationStatus.SUSPENDED))
        orgId = older.id
        otherOrgId = newer.id
        val olderWeb = projects.save(Project(orgId = older.id!!, key = "web", name = "Web", storageKey = "acme-repositories-older-web"))
        val newerWeb = projects.save(Project(orgId = newer.id!!, key = "web", name = "Web", storageKey = "org-b-repositories-newer-web"))
        projects.save(Project(orgId = newer.id!!, key = "old", name = "Old", storageKey = "org-b-repositories-newer-old", archivedAt = Instant.now()))
        val user = users.save(User(email = email, authProvider = AuthProvider.GOOGLE))
        val stranger = users.save(User(email = otherEmail, authProvider = AuthProvider.GOOGLE))
        // Saved in the order they were made, the newer one first: what decides their order is when each was made.
        val inNewer = members.save(OrgMember(orgId = newer.id!!, userId = user.id!!, role = roles.findByName(Roles.MANAGER)))
        val inOlder = members.save(OrgMember(orgId = older.id!!, userId = user.id!!))
        jdbc.update("UPDATE org_members SET created_at = now() - interval '1 day' WHERE id = ?", inOlder.id)

        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(user.id!!).map { it.orgId }).containsExactly(older.id, newer.id)
        assertThat(members.findAllByUserEmail(email).map { it.orgId to it.isManager }).containsExactly(older.id!! to false, newer.id!! to true)
        assertThat(members.findAllByUserEmail(email.uppercase())).describedAs("the address as the account stores it").isEmpty()
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(stranger.id!!)).isEmpty()
        assertThat(members.findByOrgIdAndUserId(newer.id!!, user.id!!)?.id).isEqualTo(inNewer.id)
        assertThat(members.findByOrgIdAndUserId(newer.id!!, stranger.id!!)).isNull()
        assertThat(members.existsByUserId(user.id!!)).isTrue()
        assertThat(members.existsByUserId(stranger.id!!)).isFalse()
        assertThat(members.existsByUserIdAndOrgIdNot(user.id!!, older.id!!)).isTrue()
        members.delete(inNewer)
        assertThat(members.existsByUserIdAndOrgIdNot(user.id!!, older.id!!)).isFalse()
        members.save(OrgMember(orgId = newer.id!!, userId = user.id!!, role = roles.findByName(Roles.MANAGER)))

        val rows = members.findOrganizationsOfUsers(listOf(user.id!!, stranger.id!!))
        assertThat(rows.map { listOf(it.userId, it.orgId, it.orgName, it.orgStatus, it.orgClosesWithLastMember, it.roleName) })
            .containsExactly(
                listOf(user.id, older.id, "Acme", OrganizationStatus.ACTIVE, true, null),
                listOf(user.id, newer.id, "Org B", OrganizationStatus.SUSPENDED, true, Roles.MANAGER),
            )
        assertThat(projects.findByOrgIdInAndArchivedAtIsNullOrderByCreatedAtAsc(listOf(older.id!!, newer.id!!)).map { it.id })
            .containsExactly(olderWeb.id, newerWeb.id)
    }

    private fun role(name: String) = requireNotNull(roles.findByName(name))
}
