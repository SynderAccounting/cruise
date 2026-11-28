package com.synder.cruise.guide

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.security.accessTokenOf
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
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
 * The guide's server-written parts over HTTP: any signed-in person reads them, nobody else; a part not set reads null, one set
 * on the platform level reads as written. Mia is a plain member of Acme — no manager, no administrator.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class GuideIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var settings: SettingsRepository

    @Autowired lateinit var resolver: DeliverySettingsResolver

    private val mia = "guide-mia@acme.example"
    private lateinit var fixture: TenancyFixture
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "guide")
        val person =
            users.save(
                User(
                    email = mia,
                    firstName = "Mia",
                    lastName = "Member",
                    authProvider = AuthProvider.GOOGLE,
                    roles = mutableSetOf(requireNotNull(roles.findByName(Roles.USER))),
                ),
            )
        TenancyMembers(members, projectMembers, roles)
            .join(person, fixture.acme.id!!, projects = mapOf(fixture.acmeWeb.projectId!! to setOf(Roles.DEVELOPER)))
        clearSetting()
    }

    @AfterEach
    fun tearDown() {
        clearSetting()
        users.findByEmail(mia)?.let(users::delete)
        fixture.close()
    }

    @Test
    fun `nothing is set, so the install part is null`() {
        val response = get(token = tokens.accessTokenOf(mia, users))

        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)
        assertThat(response.json().has("cliInstall")).isTrue()
        assertThat(response.json().path("cliInstall").isNull).isTrue()
    }

    @Test
    fun `a blank value reads as not set`() {
        save("   \n ")

        assertThat(get(tokens.accessTokenOf(mia, users)).json().path("cliInstall").isNull).isTrue()
    }

    @Test
    fun `a value set on the platform level is read by a plain member as written`() {
        val markdown = "**Install** from the team's page:\n\n```bash\nnpm install -g ./cruise-cli.tgz\n```"
        save(markdown)

        val response = get(tokens.accessTokenOf(mia, users))

        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)
        assertThat(response.json().path("cliInstall").asText()).isEqualTo(markdown)
    }

    @Test
    fun `nobody signed in reads nothing`() {
        save("some steps")

        assertThat(get(token = null).statusCode()).isEqualTo(401)
    }

    private fun save(value: String) {
        settings.save(SettingsEntry(key = PlatformSettingKeys.CLI_INSTALL, value = value, category = SettingsCategory.DELIVERY_SETTING))
        resolver.evict()
    }

    private fun clearSetting() {
        settings.deleteAll(settings.findAllByKey(PlatformSettingKeys.CLI_INSTALL))
        resolver.evict()
    }

    private fun get(token: String?): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI("$base/api/guide")).header("X-Cruise-Project", "web").GET()
        token?.let { request.header("Authorization", "Bearer $it") }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.json(): JsonNode = json.readTree(body())
}
