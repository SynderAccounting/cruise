package com.synder.cruise.security

import com.synder.cruise.configuration.ProjectTopics
import com.synder.cruise.configuration.WebSocketEventPublisher
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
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
import com.synder.cruise.tenancy.service.AccessDecision
import com.synder.cruise.tenancy.service.TenantAccessService
import java.net.URI
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.test.context.ActiveProfiles

/**
 * Whose topics a WebSocket session follows once people are in organizations, end to end: a real
 * server, a real STOMP client, the people and projects in the database. Acme has two projects, web and api, and Globex
 * one, web. The member is an ordinary member of Acme given web alone — a `project_members` row, the way everyone but a
 * manager reaches a project. Their session follows web's task log as the server publishes it while working for web, and
 * is refused api, a project of Acme they were not given, and Globex's web; web too, once it is archived or Acme is
 * suspended. A topic names its project by id, which a project's key may spell as well: an Acme project keyed with
 * Globex web's id opens nothing of Globex's.
 *
 * An application context with a real port (RANDOM_PORT), which a STOMP client needs and Quartz does not run in.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class WebSocketTenancyIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var events: WebSocketEventPublisher

    @Autowired lateinit var tenantAccessService: TenantAccessService

    private val member = "websocket-tenancy-dev@acme.example"

    private lateinit var fixture: TenancyFixture

    /** The member's place in Acme. */
    private lateinit var membership: OrgMember

    private val web get() = fixture.acmeWeb.projectId!!

    private val globexWeb get() = fixture.globexWeb.projectId!!

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "websocket")
        val account =
            users.save(
                User(email = member, authProvider = AuthProvider.GOOGLE, roles = mutableSetOf(requireNotNull(roles.findByName(Roles.USER)))),
            )
        membership = TenancyMembers(members, projectMembers, roles).join(account, fixture.acme.id!!, projects = mapOf(web to setOf(Roles.DEVELOPER)))
    }

    @AfterEach
    fun tearDown() {
        // The membership and its access to projects go with the person; the organizations take their projects along.
        users.findByEmail(member)?.let(users::delete)
        fixture.close()
    }

    /** A STOMP session of the member's, connected with their access token. */
    private fun memberClient() =
        StompTestClient(
            URI("ws://localhost:${environment.getRequiredProperty("local.server.port")}/ws"),
            "Bearer ${tokens.accessTokenOf(member, users)}",
        )

    /** [client] following the log of a task of web's, live: what reached it once the server, working for web, published there. */
    private fun followWebLog(client: StompTestClient): List<Any?> {
        val taskId = UUID.randomUUID().toString()
        val log = client.follow(ProjectTopics.taskLog(web, taskId))
        untilLive(log) { TenantContext.run(fixture.acmeWeb) { events.publishDeliveryUpdate(taskId, "a line of web's log") } }
        return log
    }

    @Test
    fun `a member follows the task log of the project they were given, as the server publishes it working for that project`() {
        val client = memberClient()

        val log = followWebLog(client)

        assertThat(log).first().isEqualTo("a line of web's log")
        requireNotNull(client.session).disconnect()
    }

    @Test
    fun `a session that follows their project is refused another project of their organization, one they were not given`() {
        val client = memberClient()
        followWebLog(client)

        client.follow(ProjectTopics.taskLog(fixture.acmeApi.projectId!!, UUID.randomUUID().toString()))

        assertThat(client.refusal()).isIn("Access denied", CLOSED_WITHOUT_ERROR_FRAME)
    }

    @Test
    fun `a session that follows their project is refused a project of another organization`() {
        val client = memberClient()
        followWebLog(client)

        client.follow(ProjectTopics.taskLog(globexWeb, UUID.randomUUID().toString()))

        assertThat(client.refusal()).isIn("Access denied", CLOSED_WITHOUT_ERROR_FRAME)
    }

    /** A browser keeps its WebSocket open as long as the page: what it asks to follow next is judged as things are now. */
    @Test
    fun `once their project is archived, a session that followed it follows nothing new there`() {
        val client = memberClient()
        followWebLog(client)

        projects.save(projects.findById(web).orElseThrow().apply { archivedAt = Instant.now() })
        client.follow(ProjectTopics.taskLog(web, UUID.randomUUID().toString()))

        assertThat(client.refusal()).isIn("Access denied", CLOSED_WITHOUT_ERROR_FRAME)
    }

    @Test
    fun `once their organization is suspended, a session that followed its project follows nothing new there`() {
        val client = memberClient()
        followWebLog(client)

        // Acme is deleted after each test, suspended or not.
        fixture.acme.status = OrganizationStatus.SUSPENDED
        organizations.save(fixture.acme)
        client.follow(ProjectTopics.taskLog(web, UUID.randomUUID().toString()))

        assertThat(client.refusal()).isIn("Access denied", CLOSED_WITHOUT_ERROR_FRAME)
    }

    /**
     * The member also manages Globex — a second membership the test
     * writes, as nobody gets one through the portal yet. A topic names its project, which picks the organization: the
     * session follows both organizations' projects, and an organization not theirs stays shut.
     */
    @Test
    fun `a member of two organizations follows a project of each, and an organization not theirs stays shut`() {
        TenancyMembers(members, projectMembers, roles).join(users.findByEmail(member)!!, fixture.globex.id!!, manager = true)
        val orgC = organizations.save(Organization(slug = "org-c-websocket", name = "Org C", status = OrganizationStatus.ACTIVE))
        try {
            val ops = projects.save(Project(orgId = orgC.id!!, key = "ops", name = "Ops", storageKey = "org-c-websocket-ops")).id!!
            val client = memberClient()
            followWebLog(client)
            val taskId = UUID.randomUUID().toString()

            val globexLog = client.follow(ProjectTopics.taskLog(globexWeb, taskId))
            untilLive(globexLog) { TenantContext.run(fixture.globexWeb) { events.publishDeliveryUpdate(taskId, "a line of Globex web's log") } }

            assertThat(globexLog).first().isEqualTo("a line of Globex web's log")
            client.follow(ProjectTopics.taskLog(ops, UUID.randomUUID().toString()))
            assertThat(client.refusal()).isIn("Access denied", CLOSED_WITHOUT_ERROR_FRAME)
        } finally {
            organizations.deleteById(orgC.id!!)
        }
    }

    /**
     * Access is asked by the topic's project id, and a project is named by its id or its key: asked by Globex web's id,
     * it answers with the member's Acme project keyed with that id. Only the topic's own project lets a session in.
     */
    @Test
    fun `a project of their organization keyed with another organization's project id does not open that project's topic`() {
        val lookalike = Project(orgId = fixture.acme.id!!, key = globexWeb.toString(), name = "Lookalike", storageKey = "acme-websocket-lookalike")
        val keyed = projects.save(lookalike).id!!
        projectMembers.save(ProjectMember(projectId = keyed, memberId = membership.id!!))
        val asked = tenantAccessService.decide(member, globexWeb.toString()) as? AccessDecision.Granted
        assertThat(asked?.grant?.tenant?.projectId).describedAs("asked by Globex web's id, access answers by the key").isEqualTo(keyed)
        val client = memberClient()

        client.follow(ProjectTopics.taskLog(globexWeb, UUID.randomUUID().toString()))

        assertThat(client.refusal()).isIn("Access denied", CLOSED_WITHOUT_ERROR_FRAME)
    }
}
