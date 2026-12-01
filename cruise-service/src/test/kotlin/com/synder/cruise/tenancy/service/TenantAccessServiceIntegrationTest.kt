package com.synder.cruise.tenancy.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.service.QaApprovers
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.domain.OrgMember
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.domain.ProjectMember
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import jakarta.persistence.EntityManagerFactory
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.hibernate.SessionFactory
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class TenantAccessServiceIntegrationTest {
    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var tenantAccessService: TenantAccessService

    @Autowired lateinit var entityManagerFactory: EntityManagerFactory

    @Autowired lateinit var dataSource: DataSource

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private lateinit var fixture: TenancyFixture
    private val emails =
        listOf("access-dev@acme.example", "access-boss@acme.example", "access-stranger@acme.example", "access-other@acme.example")

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "access")
        val join = TenancyMembers(members, projectMembers, roles)
        join.join(user(emails[0]), fixture.acme.id!!, projects = mapOf(fixture.acmeWeb.projectId!! to setOf(Roles.DEVELOPER)))
        join.join(user(emails[1]), fixture.acme.id!!, manager = true)
        user(emails[2])
    }

    @AfterEach
    fun tearDown() {
        (emails + anya).forEach { users.findByEmail(it)?.let(users::delete) }
        orgC?.let { organizations.deleteById(it.id!!) }
        fixture.close()
    }

    /** Anya, of two organizations: see [joinAnya]. */
    private val anya = "access-anya@example.com"

    /** An organization Anya is not in, with a project of its own: made by [joinAnya]. */
    private var orgC: Organization? = null

    private val orgCOps get() = projects.findByOrgIdAndArchivedAtIsNullOrderByCreatedAtAsc(orgC!!.id!!).single()

    /**
     * Anya: a member of Acme with no role in it — QA in its web project (A1), LEAD in its api project (A2) — since an hour ago,
     * and MANAGER of Globex (whose web project is B1) since now. Acme's web and Globex's web share the key `web`. Org C has
     * a project `ops` and is not hers.
     */
    private fun joinAnya() {
        val join = TenancyMembers(members, projectMembers, roles)
        val account = user(anya)
        val inAcme =
            join.join(
                account,
                fixture.acme.id!!,
                projects =
                    mapOf(
                        fixture.acmeWeb.projectId!! to setOf(Roles.QA),
                        fixture.acmeApi.projectId!! to setOf(Roles.LEAD),
                    ),
            )
        jdbc.update("UPDATE org_members SET created_at = now() - interval '1 hour' WHERE id = ?", inAcme.id)
        join.join(account, fixture.globex.id!!, manager = true)
        orgC =
            organizations.save(Organization(slug = "org-c-access", name = "Org C", status = OrganizationStatus.ACTIVE)).also {
                projects.save(Project(orgId = it.id!!, key = "ops", name = "Ops", storageKey = "org-c-access-ops"))
            }
    }

    private fun decision(
        email: String,
        project: String?,
        org: String?,
    ) = tenantAccessService.decide(email, project, org)

    private fun refusalOf(decision: AccessDecision) = (decision as AccessDecision.Refused).refusal

    private fun suspend(organization: Organization) {
        organizations.save(organizations.findById(organization.id!!).orElseThrow().apply { status = OrganizationStatus.SUSPENDED })
    }

    private fun user(email: String) = users.save(User(email = email, authProvider = AuthProvider.GOOGLE))

    /** emails[3], a member of Acme as each test needs one: a MANAGER or not, with roles per project. */
    private fun joinOther(
        manager: Boolean = false,
        projects: Map<UUID, Set<String>> = emptyMap(),
    ): OrgMember = TenancyMembers(members, projectMembers, roles).join(user(emails[3]), fixture.acme.id!!, manager, projects)

    /** emails[3]: a developer in Acme's web project and QA in its api project. */
    private fun joinBoth() =
        joinOther(projects = mapOf(fixture.acmeWeb.projectId!! to setOf(Roles.DEVELOPER, Roles.QA), fixture.acmeApi.projectId!! to setOf(Roles.QA)))

    private fun grant(
        email: String,
        project: String?,
    ) = (tenantAccessService.decide(email, project) as AccessDecision.Granted).grant

    private fun refusal(
        email: String,
        project: String?,
    ) = (tenantAccessService.decide(email, project) as AccessDecision.Refused).refusal.code

    /** How many JDBC statements [block] runs, as Hibernate counts them while its statistics are on. */
    private fun statementsOf(block: () -> Unit): Long {
        val statistics = entityManagerFactory.unwrap(SessionFactory::class.java).statistics
        val wasOn = statistics.isStatisticsEnabled
        statistics.isStatisticsEnabled = true
        statistics.clear()
        try {
            block()
            return statistics.prepareStatementCount
        } finally {
            statistics.isStatisticsEnabled = wasOn
        }
    }

    /**
     * The one-statement check of who acts for a task or an agent ([TenantAccessService.reaches]) answers what a request naming the
     * project is granted ([TenantAccessService.decide]) for an address as the account spells it: the manager every live project, a
     * member the ones given, and nobody an archived project, another organization's, or one of an organization that is not
     * active. Unlike [TenantAccessService.decide], which takes the stored spelling only, it also matches the address in any case.
     */
    @Test
    fun `reaches answers what decide grants a request naming the project`() {
        val web = fixture.acmeWeb.projectId!!
        val api = fixture.acmeApi.projectId!!
        val globex = fixture.globexWeb.projectId!!

        fun agrees(
            email: String,
            project: UUID,
        ): Boolean {
            val decided = tenantAccessService.decide(email, project.toString()) is AccessDecision.Granted
            assertThat(tenantAccessService.reaches(email, project)).describedAs("%s → %s", email, project).isEqualTo(decided)
            return decided
        }

        assertThat(agrees(emails[0], web)).isTrue()
        assertThat(agrees(emails[0], api)).isFalse()
        assertThat(agrees(emails[1], api)).describedAs("a manager reaches every live project").isTrue()
        assertThat(agrees(emails[2], web)).describedAs("in no organization").isFalse()
        assertThat(agrees(emails[1], globex)).describedAs("another organization's").isFalse()
        assertThat(tenantAccessService.reaches(emails[0].uppercase(), web)).describedAs("an address in any case").isTrue()
        assertThat(tenantAccessService.decide(emails[0].uppercase(), web.toString())).describedAs("decide: the stored spelling only").isInstanceOf(
            AccessDecision.Refused::class.java,
        )

        projects.save(projects.findById(api).get().apply { archivedAt = Instant.now() })
        assertThat(agrees(emails[1], api)).describedAs("archived").isFalse()

        organizations.save(organizations.findById(fixture.acme.id!!).get().apply { status = OrganizationStatus.SUSPENDED })
        assertThat(tenantAccessService.reaches(emails[0], web)).describedAs("its organization suspended").isFalse()
        assertThat(tenantAccessService.reaches(emails[1], web)).isFalse()
    }

    /**
     * A disabled account reaches nothing, whatever its membership: its requests are refused before [TenantAccessService.decide] is
     * asked, and its saved GitHub token must never act for a task it was the owner of. Enabled again, it reaches again.
     */
    @Test
    fun `a disabled account reaches no project, a manager's neither`() {
        val web = fixture.acmeWeb.projectId!!
        assertThat(tenantAccessService.reaches(emails[0], web)).isTrue()
        assertThat(tenantAccessService.reaches(emails[1], web)).isTrue()

        jdbc.update("UPDATE users SET enabled = false WHERE email IN (?, ?)", emails[0], emails[1])

        assertThat(tenantAccessService.reaches(emails[0], web)).describedAs("a member given the project").isFalse()
        assertThat(tenantAccessService.reaches(emails[1], web)).describedAs("a manager").isFalse()

        jdbc.update("UPDATE users SET enabled = true WHERE email = ?", emails[0])
        assertThat(tenantAccessService.reaches(emails[0], web)).isTrue()
    }

    @Test
    fun `a member naming no project runs in the only one they reach, with their roles there`() {
        val grant = grant(emails[0], null)

        assertThat(grant.tenant).isEqualTo(fixture.acmeWeb)
        assertThat(grant.roles).containsExactly(Roles.DEVELOPER)
    }

    @Test
    fun `a project is named by its id or by its key`() {
        assertThat(grant(emails[0], fixture.acmeWeb.projectId.toString()).tenant).isEqualTo(fixture.acmeWeb)
        assertThat(grant(emails[0], "WEB").tenant).isEqualTo(fixture.acmeWeb)
        assertThat(grant(emails[0], "${fixture.acmeWeb.projectId}".uppercase()).tenant).isEqualTo(fixture.acmeWeb)
    }

    @Test
    fun `an id names its project before any key does`() {
        // Web comes first in the organization's order: searched by id and key alike, its key would answer for api's id.
        jdbc.update("UPDATE projects SET key = ? WHERE id = ?", fixture.acmeApi.projectId.toString(), fixture.acmeWeb.projectId)

        assertThat(grant(emails[1], fixture.acmeApi.projectId.toString()).tenant).isEqualTo(fixture.acmeApi)
    }

    @Test
    fun `a project the member was not given is refused`() {
        assertThat(refusal(emails[0], fixture.acmeApi.projectId.toString())).isEqualTo(TenantRefusal.NO_PROJECT_ACCESS)
        assertThat(refusal(emails[0], fixture.globexWeb.projectId.toString())).isEqualTo(TenantRefusal.NO_PROJECT_ACCESS)
    }

    @Test
    fun `a project of another organization is refused exactly as one that does not exist`() {
        val foreign = tenantAccessService.decide(emails[0], fixture.globexWeb.projectId.toString())

        assertThat((foreign as AccessDecision.Refused).refusal.code).isEqualTo(TenantRefusal.NO_PROJECT_ACCESS)
        assertThat(tenantAccessService.decide(emails[0], UUID.randomUUID().toString())).isEqualTo(foreign)
        assertThat(tenantAccessService.decide(emails[0], "no-such-project")).isEqualTo(foreign)
    }

    @Test
    fun `access given to another organization's project grants nothing`() {
        // The schema lets a member's access name any project: only the projects of their own organization count.
        joinOther(projects = mapOf(fixture.acmeWeb.projectId!! to setOf(Roles.DEVELOPER), fixture.globexWeb.projectId!! to setOf(Roles.LEAD)))

        assertThat(refusal(emails[3], fixture.globexWeb.projectId.toString())).isEqualTo(TenantRefusal.NO_PROJECT_ACCESS)
        assertThat(grant(emails[3], null).tenant).isEqualTo(fixture.acmeWeb)
        assertThat(
            tenantAccessService
                .membershipsOf(emails[3])
                .single()
                .projects
                .map { it.project.id },
        ).containsExactly(fixture.acmeWeb.projectId)
    }

    @Test
    fun `a project gives only project roles, whatever its row names`() {
        // TenancyMembers writes the roles as given, as a bad edit of project_member_roles could.
        joinOther(projects = mapOf(fixture.acmeWeb.projectId!! to setOf(Roles.ADMIN, Roles.MANAGER, Roles.DEVELOPER)))

        assertThat(grant(emails[3], "web").roles).containsExactly(Roles.DEVELOPER)
        val membership = tenantAccessService.membershipsOf(emails[3]).single()
        assertThat(membership.projects.single().roles).containsExactly(Roles.DEVELOPER)
    }

    @Test
    fun `a manager reaches every project of the organization, and naming none runs in the oldest`() {
        assertThat(grant(emails[1], fixture.acmeApi.projectId.toString()).roles).containsExactly(Roles.MANAGER)

        assertThat(grant(emails[1], null).tenant).isEqualTo(fixture.acmeWeb)
    }

    /** What names no project — the CLI, a page's first request, the organization's pages — runs where the person was last. */
    @Test
    fun `naming none of the projects a person reaches runs in the one they opened last, with their roles there`() {
        joinBoth()
        users.updateLastProjectId(emails[3], fixture.acmeApi.projectId!!)

        val grant = grant(emails[3], null)

        assertThat(grant.tenant).isEqualTo(fixture.acmeApi)
        assertThat(grant.roles).containsExactly(Roles.QA)
    }

    @Test
    fun `a last project archived or out of reach gives way to the oldest project reached`() {
        // A third project: the manager still reaches several once api is archived.
        projects.save(Project(orgId = fixture.acme.id!!, key = "ops", name = "Ops", storageKey = "acme-access-ops"))
        users.updateLastProjectId(emails[1], fixture.globexWeb.projectId!!)
        assertThat(grant(emails[1], null).tenant).describedAs("the last project another organization's").isEqualTo(fixture.acmeWeb)

        users.updateLastProjectId(emails[1], fixture.acmeApi.projectId!!)
        projects.save(projects.findById(fixture.acmeApi.projectId!!).orElseThrow().apply { archivedAt = Instant.now() })
        assertThat(grant(emails[1], null).tenant).describedAs("the last project archived").isEqualTo(fixture.acmeWeb)
    }

    @Test
    fun `a person who reaches one project runs in it whatever their last project says`() {
        users.updateLastProjectId(emails[0], fixture.acmeApi.projectId!!)

        assertThat(grant(emails[0], null).tenant).isEqualTo(fixture.acmeWeb)
    }

    /** What the WebSocket relies on: a SUBSCRIBE always names its topic's project. */
    @Test
    fun `a project named wins over the one opened last`() {
        users.updateLastProjectId(emails[1], fixture.acmeWeb.projectId!!)

        assertThat(grant(emails[1], "api").tenant).isEqualTo(fixture.acmeApi)
    }

    @Test
    fun `a person in no organization runs as nobody whatever their last project says`() {
        users.updateLastProjectId(emails[2], fixture.acmeWeb.projectId!!)

        assertThat(grant(emails[2], null)).isEqualTo(TenantGrant(tenant = null, roles = emptySet(), member = false))
    }

    @Test
    fun `a manager given roles in a project holds them there besides MANAGER`() {
        joinOther(manager = true, projects = mapOf(fixture.acmeWeb.projectId!! to setOf(Roles.LEAD)))

        assertThat(grant(emails[3], "web").roles).containsExactlyInAnyOrder(Roles.MANAGER, Roles.LEAD)
        assertThat(grant(emails[3], "api").roles).containsExactly(Roles.MANAGER)
    }

    @Test
    fun `a member who reaches no project runs in their organization, with no project and no roles`() {
        joinOther()

        assertThat(grant(emails[3], null)).isEqualTo(TenantGrant(Tenant(fixture.acme.id!!, null, ""), emptySet(), member = true))
    }

    @Test
    fun `an archived project is reached by nobody, and is not counted among a member's projects`() {
        joinBoth()
        projects.save(projects.findById(fixture.acmeApi.projectId!!).orElseThrow().apply { archivedAt = Instant.now() })

        assertThat(refusal(emails[3], fixture.acmeApi.projectId.toString())).isEqualTo(TenantRefusal.NO_PROJECT_ACCESS)
        assertThat(refusal(emails[1], fixture.acmeApi.projectId.toString())).isEqualTo(TenantRefusal.NO_PROJECT_ACCESS)
        assertThat(grant(emails[3], null).tenant).isEqualTo(fixture.acmeWeb)
    }

    @Test
    fun `a person in no organization runs as nobody, and may name no project`() {
        val grant = grant(emails[2], null)

        assertThat(grant.tenant).isNull()
        assertThat(grant.member).isFalse()
        assertThat(refusal(emails[2], fixture.acmeWeb.projectId.toString())).isEqualTo(TenantRefusal.NOT_A_MEMBER)
    }

    /** A person in no organization does not name the seed project — nor any other. */
    @Test
    fun `a person in no organization is refused the seed project too, by its id or its key`() {
        assertThat(refusal(emails[2], SeedTenancy.PROJECT_ID.toString())).isEqualTo(TenantRefusal.NOT_A_MEMBER)
        assertThat(refusal(emails[2], "seed")).isEqualTo(TenantRefusal.NOT_A_MEMBER)
        assertThat(grant(emails[2], null)).isEqualTo(TenantGrant.NOBODY)
        assertThat(refusal(emails[0], SeedTenancy.PROJECT_ID.toString())).isEqualTo(TenantRefusal.NO_PROJECT_ACCESS)
    }

    @Test
    fun `nobody gets into an organization that is not active`() {
        fixture.acme.status = OrganizationStatus.SUSPENDED
        organizations.save(fixture.acme)

        assertThat(refusal(emails[0], null)).isEqualTo(TenantRefusal.ORG_NOT_ACTIVE)
    }

    @Test
    fun `every request asks, so a decision takes four statements however many projects the person reaches`() {
        joinBoth()

        assertThat(statementsOf { assertThat(grant(emails[3], "api").roles).containsExactly(Roles.QA) }).isEqualTo(4L)
        assertThat(statementsOf { assertThat(grant(emails[1], "web").roles).containsExactly(Roles.MANAGER) }).isEqualTo(4L)
        assertThat(statementsOf { assertThat(grant(emails[0], null).tenant).isEqualTo(fixture.acmeWeb) }).isEqualTo(4L)
        assertThat(statementsOf { assertThat(grant(emails[2], null).member).isFalse() }).isEqualTo(1L)
    }

    @Test
    fun `naming none of several projects takes one statement more, to read the last one`() {
        assertThat(statementsOf { assertThat(grant(emails[1], null).tenant).isEqualTo(fixture.acmeWeb) }).isEqualTo(5L)
    }

    /** Every membership is read, oldest first, each with its own projects. */
    @Test
    fun `a person of two organizations is described in both, oldest membership first, each with its own projects and roles`() {
        joinAnya()

        val held = tenantAccessService.membershipsOf(anya)

        assertThat(held.map { it.organization.id }).containsExactly(fixture.acme.id, fixture.globex.id)
        assertThat(held[0].member.isManager).isFalse()
        assertThat(held[0].projects.map { it.project.id to it.roles }).containsExactly(
            fixture.acmeWeb.projectId!! to setOf(Roles.QA),
            fixture.acmeApi.projectId!! to setOf(Roles.LEAD),
        )
        assertThat(held[1].member.isManager).isTrue()
        assertThat(held[1].projects.map { it.project.id to it.roles }).containsExactly(fixture.globexWeb.projectId!! to emptySet<String>())
        assertThat(tenantAccessService.membershipIn(anya, fixture.globex.id!!)?.organization?.name).isEqualTo("Globex")
        assertThat(tenantAccessService.membershipIn(anya, orgC!!.id!!)).isNull()
        assertThat(tenantAccessService.standingIn(anya, fixture.globexWeb.projectId!!)?.roles).containsExactly(Roles.MANAGER)
        assertThat(tenantAccessService.standingIn(anya, fixture.acmeApi.projectId!!)?.roles).containsExactly(Roles.LEAD)
        assertThat(tenantAccessService.standingIn(anya, orgCOps.id!!)).isNull()
        assertThat(tenantAccessService.rolesIn(anya, fixture.acmeApi.projectId!!)).containsExactly(Roles.LEAD)
        assertThat(tenantAccessService.rolesIn(anya, orgCOps.id!!)).describedAs("not reached").isEmpty()
        assertThat(tenantAccessService.membershipsOf(emails[2])).describedAs("in no organization").isEmpty()
    }

    /** The project named picks the organization, and only that membership's roles come with it. */
    @Test
    fun `a request holds the roles of the membership its project is in, never another organization's MANAGER`() {
        joinAnya()
        // Access a membership was given to another organization's project counts nowhere, that organization included.
        projectMembers.save(
            ProjectMember(
                projectId = fixture.globexWeb.projectId!!,
                memberId = members.findByOrgIdAndUserId(fixture.acme.id!!, users.findByEmail(anya)!!.id!!)!!.id!!,
                roles = mutableSetOf(roles.findByName(Roles.LEAD)!!),
            ),
        )

        val inAcme = grant(anya, fixture.acmeWeb.projectId.toString())
        val inGlobex = grant(anya, fixture.globexWeb.projectId.toString())

        assertThat(inAcme.tenant).isEqualTo(fixture.acmeWeb)
        assertThat(inAcme.roles).containsExactly(Roles.QA)
        assertThat(inGlobex.tenant).isEqualTo(fixture.globexWeb)
        assertThat(inGlobex.roles).containsExactly(Roles.MANAGER)
    }

    /** A key unique among the person's organizations names its project; another organization's is out of reach. */
    @Test
    fun `a key one organization of the person's has names its project, and a project of an organization not theirs is refused`() {
        joinAnya()

        assertThat(grant(anya, "API").let { it.tenant to it.roles }).isEqualTo(fixture.acmeApi to setOf(Roles.LEAD))
        assertThat(refusal(anya, "ops")).isEqualTo(TenantRefusal.NO_PROJECT_ACCESS)
        assertThat(refusal(anya, orgCOps.id.toString())).isEqualTo(TenantRefusal.NO_PROJECT_ACCESS)
    }

    /** A key of two of the person's organizations is no guess; naming the organization settles it, an id never needs it. */
    @Test
    fun `a key two organizations of the person's share names neither, until the organization is named`() {
        joinAnya()

        val ambiguous = refusalOf(decision(anya, "web", null))
        assertThat(ambiguous.code).isEqualTo(TenantRefusal.AMBIGUOUS_PROJECT)
        assertThat(ambiguous.message).isEqualTo("Several of your organizations have a project web — name the organization")
        assertThat(grant(anya, fixture.acmeWeb.projectId.toString()).tenant).describedAs("an id").isEqualTo(fixture.acmeWeb)

        val inGlobex = (decision(anya, "web", fixture.globex.slug.uppercase()) as AccessDecision.Granted).grant
        assertThat(inGlobex.tenant to inGlobex.roles).isEqualTo(fixture.globexWeb to setOf(Roles.MANAGER))
        val inAcme =
            (
                decision(
                    anya,
                    "WEB",
                    fixture.acme.id
                        .toString()
                        .uppercase(),
                ) as AccessDecision.Granted
            ).grant
        assertThat(inAcme.tenant to inAcme.roles).isEqualTo(fixture.acmeWeb to setOf(Roles.QA))
        assertThat(refusalOf(decision(anya, fixture.globexWeb.projectId.toString(), fixture.acme.slug)).code)
            .describedAs("a project of another of their organizations than the one named")
            .isEqualTo(TenantRefusal.NO_PROJECT_ACCESS)
    }

    /** An organization not theirs is refused exactly as one that does not exist, and the refusal names no organization. */
    @Test
    fun `an organization that is not the person's is refused, naming none`() {
        joinAnya()

        val foreign = decision(anya, null, orgC!!.slug)

        assertThat(refusalOf(foreign).code).isEqualTo(TenantRefusal.NO_ORGANIZATION_ACCESS)
        assertThat(refusalOf(foreign).message).isEqualTo("You are not a member of this organization")
        assertThat(decision(anya, null, orgC!!.id.toString())).isEqualTo(foreign)
        assertThat(decision(anya, "ops", orgC!!.slug)).isEqualTo(foreign)
        assertThat(decision(anya, null, "no-such-organization")).isEqualTo(foreign)
        assertThat(decision(emails[0], "web", fixture.globex.slug)).describedAs("a member of Acme alone").isEqualTo(foreign)
        assertThat(
            refusalOf(decision(emails[2], null, fixture.acme.slug)).code,
        ).describedAs("in no organization").isEqualTo(TenantRefusal.NOT_A_MEMBER)
    }

    /** Naming no project, the request runs where the person was last, among every organization of theirs. */
    @Test
    fun `naming no project runs in the last one opened in any organization of theirs, else the oldest membership's first`() {
        joinAnya()
        val anyaId = users.findByEmail(anya)!!.id!!

        users.updateLastProjectId(anya, fixture.acmeApi.projectId!!)
        assertThat(grant(anya, null).let { it.tenant to it.roles }).isEqualTo(fixture.acmeApi to setOf(Roles.LEAD))
        users.updateLastProjectId(anya, fixture.globexWeb.projectId!!)
        assertThat(grant(anya, null).let { it.tenant to it.roles }).isEqualTo(fixture.globexWeb to setOf(Roles.MANAGER))

        users.updateLastProjectId(anya, fixture.acmeApi.projectId!!)
        val inGlobex = (decision(anya, null, fixture.globex.slug) as AccessDecision.Granted).grant
        assertThat(inGlobex.tenant).describedAs("the organization named, the last project another's").isEqualTo(fixture.globexWeb)

        projects.save(projects.findById(fixture.acmeApi.projectId!!).orElseThrow().apply { archivedAt = Instant.now() })
        assertThat(
            grant(anya, null).let { it.tenant to it.roles },
        ).describedAs("the last project archived").isEqualTo(fixture.acmeWeb to setOf(Roles.QA))

        jdbc.update("UPDATE users SET last_project_id = NULL WHERE id = ?", anyaId)
        assertThat(grant(anya, null).tenant).describedAs("no last project").isEqualTo(fixture.acmeWeb)
    }

    /**
     * Naming an organization and no project, the request runs in the project the person opened last in that organization —
     * the membership's own last project — while they reach it there; else as a request naming none chooses within it: the
     * project they opened last anywhere, else the oldest. The membership's own costs no statement more; naming no
     * organization, it counts for nothing.
     */
    @Test
    fun `naming an organization and no project runs in the one opened last there, before the one opened last anywhere`() {
        joinAnya()
        val anyaId = users.findByEmail(anya)!!.id!!

        fun inAcme() = (decision(anya, null, fixture.acme.slug) as AccessDecision.Granted).grant.let { it.tenant to it.roles }

        members.updateLastProjectId(fixture.acme.id!!, anya, fixture.acmeApi.projectId!!)
        users.updateLastProjectId(anya, fixture.globexWeb.projectId!!)
        assertThat(inAcme()).describedAs("the last anywhere another organization's").isEqualTo(fixture.acmeApi to setOf(Roles.LEAD))
        assertThat(grant(anya, null).tenant).describedAs("no organization named").isEqualTo(fixture.globexWeb)

        users.updateLastProjectId(anya, fixture.acmeWeb.projectId!!)
        assertThat(inAcme()).describedAs("the membership's own before the last anywhere").isEqualTo(fixture.acmeApi to setOf(Roles.LEAD))
        assertThat(statementsOf { inAcme() }).describedAs("read with the membership").isEqualTo(4L)

        // Acme's ops: not given to her.
        val ops = projects.save(Project(orgId = fixture.acme.id!!, key = "ops", name = "Ops", storageKey = "acme-access-ops"))
        members.updateLastProjectId(fixture.acme.id!!, anya, ops.id!!)
        users.updateLastProjectId(anya, fixture.acmeApi.projectId!!)
        assertThat(inAcme()).describedAs("the membership's own out of reach").isEqualTo(fixture.acmeApi to setOf(Roles.LEAD))
        assertThat(statementsOf { inAcme() }).isEqualTo(5L)

        jdbc.update("UPDATE org_members SET last_project_id = NULL WHERE user_id = ? AND org_id = ?", anyaId, fixture.acme.id)
        users.updateLastProjectId(anya, fixture.globexWeb.projectId!!)
        assertThat(inAcme()).describedAs("neither in Acme: the oldest").isEqualTo(fixture.acmeWeb to setOf(Roles.QA))
    }

    /** A suspended organization does not hold the person back from an active one; with none active, the oldest says why. */
    @Test
    fun `a suspended organization gives way to an active one, and with none active the oldest names the refusal`() {
        joinAnya()
        suspend(fixture.acme)

        assertThat(grant(anya, null).let { it.tenant to it.roles }).isEqualTo(fixture.globexWeb to setOf(Roles.MANAGER))
        assertThat(refusalOf(decision(anya, fixture.acmeWeb.projectId.toString(), null)))
            .isEqualTo(TenantRefusal(TenantRefusal.ORG_NOT_ACTIVE, "Acme is suspended"))
        assertThat(refusalOf(decision(anya, null, fixture.acme.slug))).isEqualTo(TenantRefusal(TenantRefusal.ORG_NOT_ACTIVE, "Acme is suspended"))
        assertThat(refusal(anya, "web")).describedAs("a key is looked for in every organization of theirs").isEqualTo(TenantRefusal.AMBIGUOUS_PROJECT)

        suspend(fixture.globex)
        assertThat(refusalOf(decision(anya, null, null))).isEqualTo(TenantRefusal(TenantRefusal.ORG_NOT_ACTIVE, "Acme is suspended"))
        assertThat(refusalOf(decision(anya, fixture.globexWeb.projectId.toString(), null)))
            .isEqualTo(TenantRefusal(TenantRefusal.ORG_NOT_ACTIVE, "Acme is suspended"))
    }

    /**
     * Whom a QA agent may credit, and whose approval on GitHub counts, is asked of the task's own project — its
     * organization's MANAGER counts there, and nowhere else; a role in one project counts for that project alone.
     */
    @Test
    fun `an approver's roles are those held for the task's project, never another organization's`() {
        joinAnya()
        val approvers = QaApprovers(users, tenantAccessService)
        val globexBoss = "access-globex-boss@example.com"
        TenancyMembers(members, projectMembers, roles).join(user(globexBoss), fixture.globex.id!!, manager = true)

        fun check(
            email: String,
            project: Tenant,
        ) = approvers.check(email, DeliveryTask(issueKey = "ACME-1", phase = DeliveryPhase.TESTING).apply { projectId = project.projectId })

        try {
            assertThat((check(anya, fixture.globexWeb) as QaApprovers.Check.Allowed).approver.roles).containsExactly(Roles.MANAGER)
            assertThat((check(anya, fixture.acmeWeb) as QaApprovers.Check.Allowed).approver.roles).containsExactly(Roles.QA)
            assertThat((check(anya, fixture.acmeApi) as QaApprovers.Check.Refused).reason).contains("has no QA role here")
            assertThat((check(globexBoss, fixture.acmeWeb) as QaApprovers.Check.Refused).reason)
                .describedAs("a manager of another organization is outside")
                .isEqualTo("$globexBoss cannot approve this phase in this project")
            // What GitHubApproveOnApprovalService reads: the roles held in the task's project, LEAD in api for api's tasks alone.
            assertThat(tenantAccessService.standingIn(anya, fixture.acmeApi.projectId!!)?.access?.roles).containsExactly(Roles.LEAD)
            assertThat(tenantAccessService.standingIn(anya, fixture.acmeWeb.projectId!!)?.access?.roles).containsExactly(Roles.QA)
            assertThat(tenantAccessService.standingIn(anya, fixture.globexWeb.projectId!!)?.access?.roles).isEmpty()
        } finally {
            users.findByEmail(globexBoss)?.let(users::delete)
        }
    }

    /** Two organizations cost a decision no statement more than one does. */
    @Test
    fun `with two organizations a decision still takes four statements, and one more to read the last project`() {
        joinAnya()

        assertThat(statementsOf { assertThat(grant(anya, "api").roles).containsExactly(Roles.LEAD) }).isEqualTo(4L)
        assertThat(statementsOf { assertThat(decision(anya, "web", fixture.globex.slug)).isInstanceOf(AccessDecision.Granted::class.java) })
            .isEqualTo(4L)
        assertThat(statementsOf { assertThat(refusalOf(decision(anya, "web", null)).code).isEqualTo(TenantRefusal.AMBIGUOUS_PROJECT) })
            .isEqualTo(4L)
        assertThat(statementsOf { assertThat(grant(anya, null).tenant).isEqualTo(fixture.acmeWeb) }).isEqualTo(5L)
    }
}
