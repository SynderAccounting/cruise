package com.synder.cruise.audit

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.audit.domain.AuditLog
import com.synder.cruise.audit.domain.AuditOutcome
import com.synder.cruise.audit.repository.AuditLogRepository
import com.synder.cruise.security.accessTokenOf
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant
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
 * The platform's own log over HTTP: the rows of no organization and nothing else, filtered by person, module,
 * action, outcome and the organization an action was taken on, with that organization's current name. The context is
 * AdminOrganizationsIntegrationTest's: a real port, no new context.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class AdminAuditIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var logs: AuditLogRepository

    @Autowired lateinit var dataSource: DataSource

    private val ada = "admin-audit-ada@platform.example"
    private val action = "admin-audit-test"

    private lateinit var fixture: TenancyFixture
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "admin-audit")
        val held = listOf(Roles.USER, Roles.ADMIN).map { requireNotNull(roles.findByName(it)) }.toMutableSet()
        users.save(User(email = ada, firstName = "Ada", lastName = "Admin", authProvider = AuthProvider.GOOGLE, roles = held))
        val now = Instant.now()
        logs.saveAll(
            listOf(
                AuditLog(username = "dev@acme.example", action = "$action-acme", module = "delivery", orgId = fixture.acme.id, timestamp = now),
                AuditLog(username = "dev@globex.example", action = "$action-globex", module = "members", orgId = fixture.globex.id, timestamp = now),
                AuditLog(
                    username = ada,
                    action = "$action-suspend",
                    module = "platform",
                    targetEntity = AuditNote.ORGANIZATION,
                    targetId = fixture.globex.id.toString(),
                    details = """{"summary":"Suspended Globex: unpaid"}""",
                    timestamp = now.minusSeconds(1),
                ),
                AuditLog(
                    username = ada,
                    action = "$action-resume",
                    module = "platform",
                    outcome = AuditOutcome.FAILURE,
                    targetEntity = AuditNote.ORGANIZATION,
                    targetId = fixture.acme.id.toString(),
                    timestamp = now.minusSeconds(2),
                ),
                AuditLog(username = "loner@nowhere.example", action = "$action-loner", module = "settings", timestamp = now.minusSeconds(3)),
            ),
        )
    }

    @AfterEach
    fun tearDown() {
        jdbc.update("DELETE FROM audit_logs WHERE action LIKE ?", "$action%")
        users.findByEmail(ada)?.let(users::delete)
        fixture.close()
    }

    @Test
    fun `the platform's log answers the rows of no organization, newest first, never an organization's`() {
        val page = get("/api/admin/audit?action=$action")

        assertThat(page.path("items").map { it.path("action").asText() })
            .containsExactly("$action-suspend", "$action-resume", "$action-loner")
        assertThat(page.path("totalElements").asLong()).isEqualTo(3)
        val suspend = page.path("items").first()
        assertThat(suspend.path("targetEntity").asText()).isEqualTo("organization")
        assertThat(suspend.path("targetId").asText()).isEqualTo(fixture.globex.id.toString())
        assertThat(suspend.path("targetName").asText()).isEqualTo("Globex")
        assertThat(suspend.path("summary").asText()).isEqualTo("Suspended Globex: unpaid")
        assertThat(page.path("items")[2].path("targetName").isNull).isTrue()
    }

    @Test
    fun `each filter narrows the platform's rows`() {
        fun actions(query: String) = get("/api/admin/audit?action=$action&$query").path("items").map { it.path("action").asText() }

        assertThat(actions("organization=${fixture.globex.id}")).containsExactly("$action-suspend")
        assertThat(actions("organization=${fixture.acme.id}")).containsExactly("$action-resume")
        assertThat(actions("outcome=FAILURE")).containsExactly("$action-resume")
        assertThat(actions("outcome=SUCCESS")).containsExactly("$action-suspend", "$action-loner")
        assertThat(actions("module=settings")).containsExactly("$action-loner")
        assertThat(actions("username=$ada")).containsExactly("$action-suspend", "$action-resume")
        assertThat(actions("size=1")).hasSize(1)
        assertThat(call("/api/admin/audit?outcome=MAYBE").statusCode()).isEqualTo(400)
        assertThat(call("/api/admin/audit?organization=not-a-uuid").statusCode()).isEqualTo(400)
    }

    @Test
    fun `a target organization that is gone has no name`() {
        val gone = fixture.acme.id!!
        jdbc.update("DELETE FROM organizations WHERE id = ?", gone)

        val row = get("/api/admin/audit?action=$action-resume").path("items").single()

        assertThat(row.path("targetId").asText()).isEqualTo(gone.toString())
        assertThat(row.path("targetName").isNull).isTrue()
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
}
