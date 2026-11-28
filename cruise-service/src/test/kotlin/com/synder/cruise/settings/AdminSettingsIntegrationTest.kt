package com.synder.cruise.settings

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.security.accessTokenOf
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.settings.domain.SettingLevel
import com.synder.cruise.settings.domain.SettingsCatalog
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.settings.service.SettingsService
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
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
 * The server's settings on the platform admin panel over HTTP: an ADMIN in no organization views, sets and changes a row,
 * each audited in the platform's log with no organization and no value; the server reads a value just set; the settings
 * API finds and changes no server row for anyone; one Save changes sets several or none. Ada is a platform ADMIN in no organization; Bea manages Acme and is a platform ADMIN too; Hal manages Acme and is
 * no ADMIN. The context is AdminOrganizationsIntegrationTest's.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class AdminSettingsIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var settings: SettingsRepository

    @Autowired lateinit var settingsService: SettingsService

    @Autowired lateinit var resolver: DeliverySettingsResolver

    @Autowired lateinit var dataSource: DataSource

    private val ada = "admin-settings-ada@platform.example"
    private val bea = "admin-settings-bea@acme.example"
    private val cal = "admin-settings-cal@acme.example"
    private val dee = "admin-settings-dee@seed.example"
    private val gus = "admin-settings-gus@globex.example"
    private val hal = "admin-settings-hal@acme.example"
    private val everyone = listOf(ada, bea, cal, dee, gus, hal)
    private val secret = "smtp-secret-of-the-admin-settings-test"

    private lateinit var fixture: TenancyFixture
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "admin-settings")
        user(ada, Roles.ADMIN)
        val join = TenancyMembers(members, projectMembers, roles)
        join.join(user(bea, Roles.ADMIN), fixture.acme.id!!, manager = true)
        join.join(user(cal, Roles.ADMIN), fixture.acme.id!!, projects = mapOf(fixture.acmeWeb.projectId!! to setOf(Roles.DEVELOPER)))
        join.join(user(dee, Roles.ADMIN), SeedTenancy.ORG_ID, manager = true, projects = mapOf(SeedTenancy.PROJECT_ID to setOf(Roles.DEVELOPER)))
        join.join(user(gus, Roles.ADMIN), fixture.globex.id!!, manager = true)
        join.join(user(hal), fixture.acme.id!!, manager = true)
        organizations.save(fixture.globex.apply { status = OrganizationStatus.SUSPENDED })
    }

    @AfterEach
    fun tearDown() {
        jdbc.update("DELETE FROM audit_logs WHERE username IN (${everyone.joinToString { "?" }})", *everyone.toTypedArray())
        settings.deleteAll(
            settings.findAllByKey(DeliverySettingKeys.GIT_TIMEOUT_MINUTES) +
                settings.findAllByKey(DeliverySettingKeys.HTTP_CONNECT_TIMEOUT_SECONDS) +
                settings.findAllByKey(UNKNOWN),
        )
        // The seeded secret goes back to its seeded row: empty, encrypted, its description kept.
        settings.findAllByKey(PlatformSettingKeys.EMAIL_SMTP_PASSWORD).filter { it.orgId == null }.forEach {
            it.value = ""
            settings.save(it)
        }
        resolver.evict()
        everyone.forEach { users.findByEmail(it)?.let(users::delete) }
        fixture.close()
    }

    @Test
    fun `an admin in no organization views the server's settings, sets one, and the server reads it at once`() {
        val view = call(ada, "GET", "/api/admin/settings")

        assertThat(view.statusCode()).describedAs(view.body()).isEqualTo(200)
        assertThat(view.json().path("page").asText()).isEqualTo("PLATFORM")
        assertThat(view.json().path("entries").map { it.path("key").asText() })
            .containsExactlyInAnyOrderElementsOf(SettingsCatalog.of(SettingLevel.PLATFORM).map { it.key })
        assertThat(resolver.getInt(DeliverySettingKeys.GIT_TIMEOUT_MINUTES, 0)).isNotEqualTo(17)

        val set = call(ada, "PUT", "/api/admin/settings/entries/${DeliverySettingKeys.GIT_TIMEOUT_MINUTES}", """{"value":"17"}""")

        assertThat(set.statusCode()).describedAs(set.body()).isEqualTo(200)
        assertThat(set.json().path("level").asText()).isEqualTo("PLATFORM")
        assertThat(resolver.getInt(DeliverySettingKeys.GIT_TIMEOUT_MINUTES, 0)).describedAs("the cache was evicted").isEqualTo(17)
        val audit = auditOf("set-platform-setting")
        assertThat(audit["module"]).isEqualTo("platform")
        assertThat(audit["org_id"]).isNull()
        assertThat(audit["details"] as String).contains("Set ${DeliverySettingKeys.GIT_TIMEOUT_MINUTES} on the platform level").doesNotContain("17")
    }

    @Test
    fun `a secret is set masked, and its value is never in the platform's log`() {
        val key = PlatformSettingKeys.EMAIL_SMTP_PASSWORD

        val set = call(ada, "PUT", "/api/admin/settings/entries/$key", """{"value":"$secret"}""")

        assertThat(set.statusCode()).describedAs(set.body()).isEqualTo(200)
        assertThat(set.body()).doesNotContain(secret)
        val audit = auditOf("set-platform-setting")
        assertThat(audit["module"]).isEqualTo("platform")
        assertThat(audit["org_id"]).isNull()
        assertThat(audit["details"] as String).contains(key).doesNotContain(secret)
        assertThat(jdbc.queryForList("SELECT details FROM audit_logs WHERE username = ?", String::class.java, ada).joinToString())
            .doesNotContain(secret)
    }

    @Test
    fun `a platform row the catalog does not place is changed by its id, any other row is not found`() {
        val unknown = settings.save(SettingsEntry(key = UNKNOWN, value = "before", category = SettingsCategory.SYSTEM_SETTING))
        val acmes =
            settings.save(SettingsEntry(key = UNKNOWN, value = "acme's", category = SettingsCategory.SYSTEM_SETTING, orgId = fixture.acme.id))

        val changed = call(ada, "PUT", "/api/admin/settings/rows/${unknown.id}", """{"value":"after"}""")

        assertThat(changed.statusCode()).describedAs(changed.body()).isEqualTo(200)
        assertThat(settings.findById(unknown.id!!).get().value).isEqualTo("after")
        assertThat(auditOf("update-platform-setting")["details"] as String).contains(UNKNOWN).doesNotContain("after")
        assertThat(call(ada, "PUT", "/api/admin/settings/rows/${acmes.id}", """{"value":"x"}""").statusCode()).isEqualTo(404)
        assertThat(settings.findById(acmes.id!!).get().value).isEqualTo("acme's")
    }

    @Test
    fun `an organization's key is not a server setting`() {
        for (key in listOf("delivery.github-org", "GITHUB_TOKEN", "no.such.key")) {
            val refused = call(ada, "PUT", "/api/admin/settings/entries/$key", """{"value":"x"}""")

            assertThat(refused.statusCode()).describedAs(key).isEqualTo(400)
            assertThat(refused.json().path("code").asText()).describedAs(key).isEqualTo("NOT_A_SERVER_SETTING")
        }
        assertThat(settings.findAllByKey("no.such.key")).isEmpty()
    }

    @Test
    fun `the settings API finds no server row and changes none, to a manager who is a platform admin too`() {
        val sessions = settings.findAllByKey("delivery.max-concurrent-sessions").single()
        assertThat(call(bea, "PUT", "/api/settings/${sessions.id}", """{"value":"9"}""", "web").statusCode()).isEqualTo(404)

        val write = call(bea, "PUT", "/api/settings/entries/${DeliverySettingKeys.GIT_TIMEOUT_MINUTES}?level=PLATFORM", """{"value":"9"}""", "web")
        assertThat(write.statusCode()).isEqualTo(403)
        assertThat(write.json().path("message").asText()).isEqualTo("Server settings are changed at /admin/settings")
        assertThat(call(bea, "GET", "/api/settings/view?page=PLATFORM", project = "web").statusCode()).isEqualTo(400)
        assertThat(call(ada, "PUT", "/api/settings/${sessions.id}", """{"value":"9"}""").statusCode())
            .describedAs("an admin who manages nothing")
            .isEqualTo(403)
        assertThat(settings.findAllByKey(DeliverySettingKeys.GIT_TIMEOUT_MINUTES)).isEmpty()
        assertThat(settings.findById(sessions.id!!).get().value).isEqualTo(sessions.value)
    }

    /** A platform ADMIN who is a plain member of Acme — no MANAGER there — is refused by the settings API's own rule. */
    @Test
    fun `the settings API refuses a platform admin who does not manage the organization`() {
        for ((method, path) in listOf(
            "PUT" to "/api/settings/${UUID.randomUUID()}",
            "GET" to "/api/settings/view?page=PROJECT",
            "PUT" to "/api/settings/entries/${DeliverySettingKeys.GIT_TIMEOUT_MINUTES}?level=PROJECT",
        )) {
            val refused = call(cal, method, path, """{"value":"9"}""".takeIf { method == "PUT" }, project = "web")

            assertThat(refused.statusCode()).describedAs("$method $path: ${refused.body()}").isEqualTo(403)
        }
        assertThat(call(cal, "GET", "/api/auth/me", project = "web").statusCode()).describedAs("the request itself is let in").isEqualTo(200)
        assertThat(settings.findAllByKey(DeliverySettingKeys.GIT_TIMEOUT_MINUTES)).isEmpty()
    }

    /**
     * A MANAGER of the seed organization who is a platform ADMIN, sending the project header as the app does: the admin panel's write runs
     * as nobody all the same, and its row lands in the platform's log, not the seed organization's.
     */
    @Test
    fun `a platform write of a manager of the seed organization sending a project is audited with no organization`() {
        val set = call(dee, "PUT", "/api/admin/settings/entries/${DeliverySettingKeys.GIT_TIMEOUT_MINUTES}", """{"value":"18"}""", "seed")

        assertThat(set.statusCode()).describedAs(set.body()).isEqualTo(200)
        val row = jdbc.queryForMap("SELECT org_id, project_id, module FROM audit_logs WHERE username = ? AND action = 'set-platform-setting'", dee)
        assertThat(row["org_id"]).isNull()
        assertThat(row["project_id"]).isNull()
        assertThat(row["module"]).isEqualTo("platform")
    }

    /** An ADMIN whose own organization is suspended still runs the server's settings. */
    @Test
    fun `an admin whose organization is suspended sets and changes a server setting`() {
        val set = call(gus, "PUT", "/api/admin/settings/entries/${PlatformSettingKeys.EMAIL_SMTP_PASSWORD}", """{"value":"$secret"}""")
        assertThat(set.statusCode()).describedAs(set.body()).isEqualTo(200)
        val rowId = set.json().path("id").asText()

        val changed = call(gus, "PUT", "/api/admin/settings/rows/$rowId", """{"value":"$secret-2"}""")

        assertThat(changed.statusCode()).describedAs(changed.body()).isEqualTo(200)
        assertThat(changed.body()).doesNotContain(secret)
        assertThat(settingsService.decrypted(settings.findById(UUID.fromString(rowId)).get())).isEqualTo("$secret-2")
    }

    @Test
    fun `one save sets several server settings, audited once with their keys and never their values`() {
        val saved =
            call(
                ada,
                "PUT",
                "/api/admin/settings/entries",
                """{"changes":[{"key":"${DeliverySettingKeys.GIT_TIMEOUT_MINUTES}","value":"21"},""" +
                    """{"key":"${DeliverySettingKeys.HTTP_CONNECT_TIMEOUT_SECONDS}","value":"13"}]}""",
            )

        assertThat(saved.statusCode()).describedAs(saved.body()).isEqualTo(204)
        assertThat(resolver.getInt(DeliverySettingKeys.GIT_TIMEOUT_MINUTES, 0)).describedAs("the cache was evicted").isEqualTo(21)
        assertThat(resolver.getInt(DeliverySettingKeys.HTTP_CONNECT_TIMEOUT_SECONDS, 0)).isEqualTo(13)
        val audit = auditOf("save-platform-settings")
        assertThat(audit["module"]).isEqualTo("platform")
        assertThat(audit["org_id"]).isNull()
        assertThat(audit["details"] as String)
            .contains(
                "Saved 2 settings on the platform level",
                DeliverySettingKeys.GIT_TIMEOUT_MINUTES,
                DeliverySettingKeys.HTTP_CONNECT_TIMEOUT_SECONDS,
            ).doesNotContain("21")
    }

    @Test
    fun `one refused change of a save stores none of it`() {
        val refused =
            call(
                ada,
                "PUT",
                "/api/admin/settings/entries",
                """{"changes":[{"key":"${DeliverySettingKeys.GIT_TIMEOUT_MINUTES}","value":"22"},{"key":"delivery.github-org","value":"x"}]}""",
            )

        assertThat(refused.statusCode()).describedAs(refused.body()).isEqualTo(400)
        assertThat(refused.json().path("code").asText()).isEqualTo("NOT_A_SERVER_SETTING")
        assertThat(settings.findAllByKey(DeliverySettingKeys.GIT_TIMEOUT_MINUTES)).isEmpty()
    }

    @Test
    fun `a save names each server setting once, gives each a value, and is the platform admin's alone`() {
        val key = DeliverySettingKeys.GIT_TIMEOUT_MINUTES
        for (body in listOf(
            """{"changes":[]}""",
            """{"changes":[{"key":"$key","value":"5"},{"key":"$key","value":"6"}]}""",
            """{"changes":[{"key":"$key","reset":true}]}""",
            """{"changes":[{"key":"$key"}]}""",
        )) {
            val refused = call(ada, "PUT", "/api/admin/settings/entries", body)

            assertThat(refused.statusCode()).describedAs("$body: ${refused.body()}").isEqualTo(400)
        }
        val notAdmin = call(hal, "PUT", "/api/admin/settings/entries", """{"changes":[{"key":"$key","value":"5"}]}""", "web")
        assertThat(notAdmin.statusCode()).describedAs(notAdmin.body()).isEqualTo(403)
        assertThat(settings.findAllByKey(key)).isEmpty()
    }

    private fun auditOf(action: String): Map<String, Any?> =
        jdbc.queryForMap("SELECT module, org_id, details FROM audit_logs WHERE username = ? AND action = ?", ada, action)

    private fun user(
        email: String,
        vararg onAccount: String,
    ): User {
        val held = (listOf(Roles.USER) + onAccount).map { requireNotNull(roles.findByName(it)) }.toMutableSet()
        return users.save(User(email = email, firstName = "Set", lastName = "Tings", authProvider = AuthProvider.GOOGLE, roles = held))
    }

    private fun call(
        email: String,
        method: String,
        path: String,
        body: String? = null,
        project: String? = null,
    ): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Authorization", "Bearer ${tokens.accessTokenOf(email, users)}")
                .header("Content-Type", "application/json")
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        project?.let { request.header("X-Cruise-Project", it) }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.json(): JsonNode = json.readTree(body())

    private companion object {
        const val UNKNOWN = "admin-settings.test-unknown"
    }
}
