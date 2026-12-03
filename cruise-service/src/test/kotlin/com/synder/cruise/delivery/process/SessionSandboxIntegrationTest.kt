package com.synder.cruise.delivery.process

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.service.LocalSessionPolicy
import com.synder.cruise.delivery.service.LocalSessionRefused
import com.synder.cruise.security.accessTokenOf
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.TestTenancy
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

/**
 * On the database the migrations built: a project's runs get its own HOME, the seed project's too; the session sandbox
 * ships off, a platform ADMIN switches it, its self-check is theirs to read —
 * and switched on where it cannot run (this test's machine, as a rule), every agent run is refused while a clone is not.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class SessionSandboxIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var settings: DeliverySettingsResolver

    @Autowired lateinit var runs: AgentRuns

    @Autowired lateinit var localSessions: LocalSessionPolicy

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var dataSource: DataSource

    @TempDir lateinit var repos: File

    private val admin = "session-sandbox-admin@platform.example"
    private val member = "session-sandbox-member@platform.example"
    private lateinit var fixture: TenancyFixture
    private var reposBasePath: String? = null
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "sandbox")
        users.save(User(email = admin, firstName = "Plat", lastName = "Form", authProvider = AuthProvider.GOOGLE, roles = held(Roles.ADMIN)))
        users.save(User(email = member, firstName = "Mem", lastName = "Ber", authProvider = AuthProvider.GOOGLE, roles = held()))
        reposBasePath = jdbc.queryForObject(BASE_ROW, String::class.java, DeliverySettingKeys.REPOS_BASE_PATH)
        pointTheRepositoriesAt(repos.absolutePath)
    }

    @AfterEach
    fun tearDown() {
        jdbc.update("UPDATE settings SET value = 'off' WHERE key = ? AND org_id IS NULL AND project_id IS NULL", DeliverySettingKeys.SESSION_SANDBOX)
        pointTheRepositoriesAt(reposBasePath)
        jdbc.update("DELETE FROM audit_logs WHERE username IN (?, ?)", admin, member)
        listOf(admin, member).forEach { email -> users.findByEmail(email)?.let(users::delete) }
        fixture.close()
    }

    @Test
    fun `a project's runs get its own HOME and temporary directory, the seed project's too`() {
        val project = mutableMapOf("HOME" to "/server-home")
        val seed = mutableMapOf("HOME" to "/server-home")

        val projectRun = TenantContext.run(fixture.acmeWeb) { runs.open(project) }
        val seedRun = TenantContext.run(TestTenancy.SEED) { runs.open(seed) }

        val root = File(repos, ".projects/${fixture.acmeWeb.storageKey}")
        assertThat(project["HOME"]).isEqualTo(File(root, ".home").absolutePath)
        assertThat(project["TMPDIR"]).isEqualTo(requireNotNull(projectRun.temp).absolutePath)
        assertThat(project["GRADLE_USER_HOME"]).isEqualTo(File(root, ".gradle").absolutePath)
        assertThat(File(root, ".home")).isDirectory()
        val seedRoot = File(repos, ".projects/${TestTenancy.SEED.storageKey}")
        assertThat(seed["HOME"]).isEqualTo(File(seedRoot, ".home").absolutePath)
        assertThat(seed["TMPDIR"]).isEqualTo(requireNotNull(seedRun.temp).absolutePath)
        assertThat(projectRun.sandboxed || seedRun.sandboxed).describedAs("the sandbox ships off").isFalse()
        projectRun.close()
        seedRun.close()
        assertThat(projectRun.temp).doesNotExist()
        assertThat(seedRun.temp).doesNotExist()
    }

    @Test
    fun `the sandbox ships off, and a platform admin switches it - off or on, nothing else`() {
        assertThat(jdbc.queryForObject(BASE_ROW, String::class.java, DeliverySettingKeys.SESSION_SANDBOX)).isEqualTo("off")

        assertThat(put(admin, """{"value":"maybe"}""").statusCode()).isEqualTo(400)
        val on = put(admin, """{"value":"On"}""")

        assertThat(on.statusCode()).describedAs(on.body()).isEqualTo(200)
        assertThat(jdbc.queryForObject(BASE_ROW, String::class.java, DeliverySettingKeys.SESSION_SANDBOX)).isEqualTo("on")
        assertThat(put(member, """{"value":"off"}""").statusCode()).isEqualTo(403)
    }

    @Test
    fun `the self-check is a platform admin's to read and to run again`() {
        val status = get(admin, "/api/admin/sandbox")
        val again = post(admin, "/api/admin/sandbox/check")

        assertThat(status.statusCode()).isEqualTo(200)
        assertThat(again.statusCode()).isEqualTo(200)
        val body = json.readTree(again.body())
        assertThat(body.path("enabled").asBoolean()).isFalse()
        assertThat(body.path("line").asText()).startsWith("Session sandbox: ")
        if (!body.path("available").asBoolean()) assertThat(body.path("reason").asText()).isNotBlank()
        assertThat(get(member, "/api/admin/sandbox").statusCode()).isEqualTo(403)
        assertThat(post(member, "/api/admin/sandbox/check").statusCode()).isEqualTo(403)
    }

    /** Fail-closed: switched on where bwrap cannot run, every agent run is refused and says why; nothing runs unsandboxed. */
    @Test
    fun `switched on where it cannot run, every agent run is refused with the self-check's reason, and a clone is not`() {
        val status = json.readTree(post(admin, "/api/admin/sandbox/check").body())
        assumeFalse(status.path("available").asBoolean(), "bwrap runs here: nothing to refuse")
        assertThat(put(admin, """{"value":"on"}""").statusCode()).isEqualTo(200)

        val refusal = TenantContext.run(TestTenancy.SEED) { localSessions.agentRefusal(claude = false) }

        assertThat(refusal).startsWith("The session sandbox is on, but it cannot run on this server: ${status.path("reason").asText()}")
        assertThat(TenantContext.run(TestTenancy.SEED) { localSessions.refusal(claude = false) }).isNull()
        assertThatThrownBy { TenantContext.run(TestTenancy.SEED) { runs.open(mutableMapOf()) } }
            .isInstanceOf(LocalSessionRefused::class.java)
            .hasMessage(refusal)
        assertThat(json.readTree(get(admin, "/api/admin/sandbox").body()).path("enabled").asBoolean()).isTrue()
    }

    private fun held(vararg extra: String) = (listOf(Roles.USER) + extra).map { requireNotNull(roles.findByName(it)) }.toMutableSet()

    private fun pointTheRepositoriesAt(path: String?) {
        jdbc.update("UPDATE settings SET value = ? WHERE key = ? AND org_id IS NULL", path, DeliverySettingKeys.REPOS_BASE_PATH)
        settings.evict()
    }

    private fun put(
        who: String,
        body: String,
    ): HttpResponse<String> =
        send(
            who,
            HttpRequest
                .newBuilder(URI("$base/api/admin/settings/entries/${DeliverySettingKeys.SESSION_SANDBOX}"))
                .PUT(HttpRequest.BodyPublishers.ofString(body)),
        ).also { settings.evict() }

    private fun get(
        who: String,
        path: String,
    ): HttpResponse<String> = send(who, HttpRequest.newBuilder(URI("$base$path")).GET())

    private fun post(
        who: String,
        path: String,
    ): HttpResponse<String> = send(who, HttpRequest.newBuilder(URI("$base$path")).POST(HttpRequest.BodyPublishers.noBody()))

    private fun send(
        who: String,
        request: HttpRequest.Builder,
    ): HttpResponse<String> =
        http.send(
            request
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer ${tokens.accessTokenOf(who, users)}")
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    private companion object {
        const val BASE_ROW = "SELECT value FROM settings WHERE key = ? AND org_id IS NULL AND project_id IS NULL"
    }
}
