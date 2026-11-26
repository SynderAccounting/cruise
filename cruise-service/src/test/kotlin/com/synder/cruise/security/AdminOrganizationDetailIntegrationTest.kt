package com.synder.cruise.security

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.domain.AgentStatus
import com.synder.cruise.delivery.domain.Chat
import com.synder.cruise.delivery.domain.ChatMessage
import com.synder.cruise.delivery.domain.ChatMessageRole
import com.synder.cruise.delivery.domain.DeliveryAgent
import com.synder.cruise.delivery.domain.DeliveryRepo
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.repository.ChatMessageRepository
import com.synder.cruise.delivery.repository.ChatRepository
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.repository.DeliveryRepoRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.domain.OrgInvitation
import com.synder.cruise.tenancy.repository.OrgInvitationRepository
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

/**
 * One organization's platform admin page over HTTP: its counts, who changed its status, whether
 * each connection is set — never a value — and its projects, live first; and none of its content. Ada is a platform
 * ADMIN in no organization. Acme: Bea manages it, Cal's account is disabled, Dan is a member; one invitation open; its api
 * project archived by Bea. The context is AdminOrganizationsIntegrationTest's.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class AdminOrganizationDetailIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var invitations: OrgInvitationRepository

    @Autowired lateinit var agents: DeliveryAgentRepository

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var repos: DeliveryRepoRepository

    @Autowired lateinit var settings: SettingsRepository

    @Autowired lateinit var chats: ChatRepository

    @Autowired lateinit var messages: ChatMessageRepository

    @Autowired lateinit var dataSource: DataSource

    private val ada = "admin-detail-ada@platform.example"
    private val bea = "admin-detail-bea@acme.example"
    private val cal = "admin-detail-cal@acme.example"
    private val dan = "admin-detail-dan@acme.example"

    private lateinit var fixture: TenancyFixture
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"
    private val acme get() = fixture.acme.id!!

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "admin-detail")
        val join = TenancyMembers(members, projectMembers, roles)
        user(ada, "Ada", Roles.ADMIN)
        val boss = user(bea, "Bea")
        join.join(boss, acme, manager = true)
        join.join(user(cal, "Cal").apply { enabled = false }.let(users::save), acme)
        join.join(user(dan, "Dan"), acme)
        invitations.save(
            OrgInvitation(
                orgId = acme,
                email = "admin-detail-invitee@acme.example",
                tokenHash = "d".repeat(64),
                expiresAt = Instant.now().plus(Duration.ofDays(1)),
            ),
        )
        invitations.save(
            OrgInvitation(
                orgId = acme,
                email = "admin-detail-late@acme.example",
                tokenHash = "e".repeat(64),
                expiresAt = Instant.now().minusSeconds(60),
            ),
        )
        TenantContext.run(fixture.acmeWeb) {
            agents.save(DeliveryAgent(name = "admin-detail-a1", ownerEmail = dan, phases = "IMPLEMENT", tokenHash = "a".repeat(64)))
            agents.save(DeliveryAgent(name = "admin-detail-a2", ownerEmail = dan, phases = "IMPLEMENT", tokenHash = "b".repeat(64)))
            agents.save(
                DeliveryAgent(
                    name = "admin-detail-a3",
                    ownerEmail = dan,
                    phases = "IMPLEMENT",
                    tokenHash = "c".repeat(64),
                    status = AgentStatus.DISABLED,
                ),
            )
            tasks.save(DeliveryTask(issueKey = "ACM-77", summary = "The acme secret plan"))
            repos.save(DeliveryRepo(name = "acme-secret-repo"))
            val chat = chats.save(Chat(title = "Acme's pricing chat", repoTargets = "web", primaryRepo = "web", createdBy = dan))
            messages.save(
                ChatMessage(chatId = chat.id!!, role = ChatMessageRole.USER, content = "What if we doubled the price?", author = dan),
            )
        }
        setting("JIRA_URL", "https://acme-secret.atlassian.net")
        setting("JIRA_EMAIL", "jira@acme.example")
        setting("JIRA_TOKEN", "jira-secret-token")
        setting("GITHUB_TOKEN", "ghp_acme_secret")
        setting("delivery.github-org", "acme-secret-org")
        setting("GITHUB_TOKEN", "ghp_web_secret", fixture.acmeWeb)
        setting("SLACK_TOKEN", "xoxb-acme-secret")
        setting("SLACK_TOKEN", "xoxb-api-secret", fixture.acmeApi)
        setting("SLACK_SIGNING_SECRET", "slack-api-signing-secret", fixture.acmeApi)
        setting("CLAUDE_CODE_OAUTH_TOKEN", "")
        organizations.save(fixture.acme.apply { statusChangedBy = boss.id })
        projects.save(
            projects.findById(fixture.acmeApi.projectId!!).get().apply {
                archivedAt = Instant.now()
                archivedBy = boss.id
            },
        )
    }

    @AfterEach
    fun tearDown() {
        jdbc.update("DELETE FROM audit_logs WHERE username = ?", ada)
        listOf(ada, bea, cal, dan).forEach { users.findByEmail(it)?.let(users::delete) }
        fixture.close()
    }

    @Test
    fun `the page counts the organization's people, invitations and agents, and names who changed its status`() {
        val page = get("/api/admin/organizations/$acme")

        assertThat(page.path("name").asText()).isEqualTo("Acme")
        assertThat(page.path("status").asText()).isEqualTo("ACTIVE")
        assertThat(page.path("statusChangedBy").asText()).isEqualTo(bea)
        assertThat(page.path("people").path("members").asInt()).isEqualTo(3)
        assertThat(page.path("people").path("disabled").asInt()).isEqualTo(1)
        assertThat(page.path("people").path("invitationsPending").asInt()).describedAs("the expired one is not open").isEqualTo(1)
        assertThat(page.path("people").path("managers").map { it.path("name").asText() to it.path("email").asText() })
            .containsExactly("Bea Test" to bea)
        assertThat(page.path("agents").path("active").asInt()).isEqualTo(2)
        assertThat(page.path("agents").path("disabled").asInt()).isEqualTo(1)
        assertThat(page.path("localSessions").asBoolean()).isFalse()
        assertThat(page.path("qaEnabled").asBoolean()).isFalse()
        // Session limits: one session of its own, as every organization but the seed one has, and nothing of it running.
        assertThat(page.path("sessionLimit").asInt()).isEqualTo(1)
        assertThat(page.path("platformSessionLimit").asInt()).isPositive()
        assertThat(page.path("sessionsInUse").asInt()).isZero()
    }

    @Test
    fun `each connection says whether it is set, on the organization and in how many projects, never a value`() {
        val connections = get("/api/admin/organizations/$acme").path("connections")

        fun presence(name: String) = connections.path(name).let { it.path("organization").asBoolean() to it.path("projects").asInt() }
        assertThat(presence("jira")).isEqualTo(true to 0)
        assertThat(presence("github")).describedAs("web overrides the token, the organization's GitHub org completes it").isEqualTo(true to 1)
        assertThat(presence("slack")).describedAs("no signing secret on the organization; api's own pair is the archived api's").isEqualTo(false to 0)
        assertThat(presence("claude")).describedAs("saved empty is not set").isEqualTo(false to 0)
    }

    @Test
    fun `the projects are listed live first, with who archived one, and only an archived one is deletable`() {
        val listed = get("/api/admin/organizations/$acme").path("projects")

        assertThat(listed.map { it.path("key").asText() }).containsExactly("web", "api")
        val web = listed[0]
        val api = listed[1]
        assertThat(web.path("archivedAt").isNull).isTrue()
        assertThat(web.path("deletable").asBoolean()).isFalse()
        assertThat(api.path("archivedAt").isNull).isFalse()
        assertThat(api.path("archivedBy").asText()).isEqualTo(bea)
        assertThat(api.path("deletable").asBoolean()).isTrue()
        assertThat(api.path("id").asText()).isEqualTo(fixture.acmeApi.projectId.toString())
    }

    @Test
    fun `the page carries none of the organization's content`() {
        val body = call("/api/admin/organizations/$acme").body()

        for (secret in listOf(
            "acme-secret",
            "jira-secret-token",
            "ghp_",
            "xoxb-",
            "slack-api-signing-secret",
            "ACM-77",
            "secret plan",
            "jira@acme",
            // Invitation addresses, agents' names, the emails of members who manage nothing, chats.
            "admin-detail-invitee",
            "admin-detail-late",
            "admin-detail-a1",
            "admin-detail-a2",
            "admin-detail-a3",
            cal,
            dan,
            "pricing chat",
            "doubled the price",
        )) {
            assertThat(body).describedAs(secret).doesNotContain(secret)
        }
        assertThat(body).describedAs("a manager is named, with their email").contains(bea)
    }

    @Test
    fun `an unknown organization is not found`() {
        assertThat(call("/api/admin/organizations/${UUID.randomUUID()}").statusCode()).isEqualTo(404)
        assertThat(call("/api/admin/organizations/not-an-id").statusCode()).isEqualTo(400)
    }

    private fun setting(
        key: String,
        value: String,
        project: Tenant? = null,
    ) {
        settings.save(
            SettingsEntry(key = key, value = value, category = SettingsCategory.INTEGRATION_TOKEN, orgId = acme, projectId = project?.projectId),
        )
    }

    private fun get(path: String): JsonNode {
        val response = call(path)
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)
        return json.readTree(response.body())
    }

    private fun call(path: String): HttpResponse<String> =
        http.send(
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Authorization", "Bearer ${tokens.accessTokenOf(ada, users)}")
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    private fun user(
        email: String,
        firstName: String,
        vararg onAccount: String,
    ): User {
        val held = (listOf(Roles.USER) + onAccount).map { requireNotNull(roles.findByName(it)) }.toMutableSet()
        return users.save(User(email = email, firstName = firstName, lastName = "Test", authProvider = AuthProvider.GOOGLE, roles = held))
    }
}
