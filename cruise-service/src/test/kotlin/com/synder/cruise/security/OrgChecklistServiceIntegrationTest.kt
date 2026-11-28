package com.synder.cruise.security

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryAgent
import com.synder.cruise.delivery.external.service.AgentRegistryService
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.dto.CreateOrganizationRequest
import com.synder.cruise.security.dto.NewOrganizationProject
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.OrganizationCreated
import com.synder.cruise.security.service.OrganizationOnboardingService
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.domain.OrgMember
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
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
 * Get started over HTTP: the checklist of an organization the wizard has just made,
 * and of the same organization once its connections, its agents and its project's settings are set. Chloe makes Acme Ltd
 * and manages it; Dev is a member who manages nothing; Carl manages the seed organization.
 *
 * The context is OrganizationGatesIntegrationTest's — a real port — so no new one starts.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class OrgChecklistServiceIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var agents: DeliveryAgentRepository

    @Autowired lateinit var settingsRows: SettingsRepository

    @Autowired lateinit var settings: DeliverySettingsResolver

    @Autowired lateinit var organizationOnboardingService: OrganizationOnboardingService

    @Autowired lateinit var dataSource: DataSource

    @TempDir lateinit var repos: File

    private val chloe = "checklist-chloe@acme.example"
    private val dev = "checklist-dev@acme.example"
    private val carl = "checklist-carl@seed.example"

    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    private var modeBefore: String? = null
    private var reposBefore: String? = null

    @BeforeEach
    fun setUp() {
        listOf(chloe, dev, carl).forEach { email ->
            users.save(
                User(
                    email = email,
                    authProvider = AuthProvider.LOCAL,
                    roles = mutableSetOf(requireNotNull(roles.findByName(Roles.USER))),
                    emailVerifiedAt = Instant.now(),
                ),
            )
        }
        modeBefore = platformValue(PlatformSettingKeys.SIGNUP_MODE)
        reposBefore = platformValue(DeliverySettingKeys.REPOS_BASE_PATH)
        setPlatform(PlatformSettingKeys.SIGNUP_MODE, "OPEN")
        setPlatform(DeliverySettingKeys.REPOS_BASE_PATH, repos.absolutePath)
    }

    @AfterEach
    fun tearDown() {
        setPlatform(PlatformSettingKeys.SIGNUP_MODE, modeBefore)
        setPlatform(DeliverySettingKeys.REPOS_BASE_PATH, reposBefore)
        val chloeId = users.findByEmail(chloe)?.id
        for (org in jdbc.queryForList("SELECT id FROM organizations WHERE created_by = ?", UUID::class.java, chloeId)) {
            jdbc.update("DELETE FROM audit_logs WHERE org_id = ?", org)
            jdbc.update("DELETE FROM organizations WHERE id = ?", org)
        }
        listOf(chloe, dev, carl).forEach { users.findByEmail(it)?.let(users::delete) }
    }

    @Test
    fun `a fresh organization has its profile done, connections, agents, project and team to do`() {
        acme()

        val response = checklist(chloe)

        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)
        val body = response.json()
        assertThat(body.path("organizationName").asText()).isEqualTo("Acme Ltd")
        assertThat(body.path("localSessions").asBoolean()).isFalse()
        assertThat(body.path("syncLabel").isNull).isTrue()
        assertThat(body.path("suggested").asBoolean()).describedAs("a wizard's organization is offered its checklist").isTrue()
        val steps = body.path("steps")
        assertThat(steps.map { it.path("id").asText() }).containsExactly("profile", "connections", "project", "agents", "team")
        val (profile, connections, project, agentsStep, team) = steps.toList()
        assertThat(profile.path("done").asBoolean()).isTrue()
        assertThat(profile.path("summary").asText()).isEqualTo("Acme Ltd · acme.example")
        assertThat(profile.has("githubOrg")).describedAs("a step carries only its own fields").isFalse()
        assertThat(connections.path("done").asBoolean()).isFalse()
        assertThat(connections.path("jiraConfigured").asBoolean()).isFalse()
        assertThat(connections.path("githubConfigured").asBoolean()).isFalse()
        assertThat(connections.has("githubOrg") && connections.path("githubOrg").isNull).isTrue()
        // Jira is optional: a project without it makes its tasks in Cruise.
        assertThat(connections.path("missing").map { it.asText() }).containsExactly("GitHub organization", "GitHub token")
        assertThat(agentsStep.path("done").asBoolean()).isFalse()
        assertThat(agentsStep.path("missing").map { it.asText() }).containsExactly("RESEARCH", "DESIGN", "PLAN", "IMPLEMENT", "REVIEW")
        assertThat(project.path("projectKey").asText()).isEqualTo("storefront")
        assertThat(project.path("projectName").asText()).isEqualTo("Storefront")
        assertThat(
            project.path("missing").map {
                it.asText()
            },
        ).containsExactly("No repositories", "Primary repository not set", "Base branch not set")
        assertThat(team.path("done").asBoolean()).isFalse()
        assertThat(team.path("counted").asBoolean()).isTrue()
        assertThat(team.path("missing").map { it.asText() }).containsExactly("No one invited yet")
        assertThat(steps.filter { it.path("counted").asBoolean() }).hasSize(5)
        assertThat(steps.count { it.path("counted").asBoolean() && it.path("done").asBoolean() }).isEqualTo(1)
    }

    @Test
    fun `with its connections, an agent for every phase it runs, its project set and a second member, five of five are done`() {
        val created = acme()
        val orgId = created.organization.id!!
        val project = created.project!!.project
        val tenant = Tenant(orgId, project.id, project.storageKey)
        orgRow(orgId, IntegrationKeys.JIRA_URL, "https://acme.atlassian.net", SettingsCategory.INTEGRATION_TOKEN)
        orgRow(orgId, IntegrationKeys.JIRA_EMAIL, "bot@acme.example", SettingsCategory.INTEGRATION_TOKEN)
        orgRow(orgId, IntegrationKeys.JIRA_TOKEN, "jira-token", SettingsCategory.INTEGRATION_TOKEN)
        orgRow(orgId, DeliverySettingKeys.GITHUB_ORG, "acme", SettingsCategory.DELIVERY_SETTING)
        orgRow(orgId, IntegrationKeys.GITHUB_TOKEN, "github-token", SettingsCategory.INTEGRATION_TOKEN)
        projectRow(tenant, DeliverySettingKeys.JIRA_PROJECT_KEY, "ACME")
        projectRow(tenant, DeliverySettingKeys.TARGET_REPOS, """["storefront-api"]""")
        projectRow(tenant, DeliverySettingKeys.PRIMARY_REPO, "storefront-api")
        projectRow(tenant, DeliverySettingKeys.BASE_BRANCH, "main")
        projectRow(tenant, DeliverySettingKeys.PHASES_BY_ISSUE_TYPE, """{"Default":["RESEARCH","IMPLEMENT"]}""")
        projectRow(tenant, DeliverySettingKeys.JIRA_SYNC_LABEL, "AI")
        jdbc.update("UPDATE settings SET value = 'true' WHERE key = ? AND project_id = ?", DeliverySettingKeys.JIRA_SYNC_ENABLED, project.id)
        agent(tenant, "checklist-implementer", "IMPLEMENT")
        settings.evict()

        assertThat(agentsMissing()).describedAs("the Default runs RESEARCH, which no agent serves").containsExactly("RESEARCH")
        agent(tenant, "checklist-researcher", "RESEARCH,PLAN")
        assertThat(agentsMissing()).describedAs("a project that runs no REVIEW needs no agent for it").isEmpty()

        jdbc.update(
            "UPDATE settings SET value = ? WHERE key = ? AND project_id = ?",
            """{"Default":["RESEARCH","IMPLEMENT","REVIEW"]}""",
            DeliverySettingKeys.PHASES_BY_ISSUE_TYPE,
            project.id,
        )
        settings.evict()
        assertThat(agentsMissing()).describedAs("REVIEW's reworks follow IMPLEMENT's agent, which does not serve it").containsExactly("REVIEW")
        agent(tenant, "checklist-reviewer", "REVIEW")
        assertThat(agentsMissing()).describedAs("an agent that serves REVIEW alone never gets IMPLEMENT's reworks").containsExactly("REVIEW")

        agent(tenant, "checklist-builder", "IMPLEMENT,REVIEW")
        assertThat(
            checklist(chloe)
                .json()
                .path("steps")[4]
                .path("done")
                .asBoolean(),
        ).describedAs("one member is no team").isFalse()
        members.save(OrgMember(orgId = orgId, userId = users.findByEmail(dev)!!.id!!))
        val body = checklist(chloe).json()

        val steps = body.path("steps")
        assertThat(steps.filter { it.path("counted").asBoolean() }.map { it.path("done").asBoolean() }).containsExactly(true, true, true, true, true)
        assertThat(steps.flatMap { step -> step.path("missing").map { it.asText() } }).isEmpty()
        assertThat(steps[1].path("jiraConfigured").asBoolean()).isTrue()
        assertThat(steps[1].path("githubConfigured").asBoolean()).isTrue()
        assertThat(steps[1].path("githubOrg").asText()).isEqualTo("acme")
        assertThat(body.path("syncLabel").asText()).isEqualTo("AI")
    }

    /** The team step is done once the organization sent an invitation, whatever became of it. */
    @Test
    fun `the team step is done once the organization sent its first invitation`() {
        acme()
        assertThat(teamStep().path("done").asBoolean()).isFalse()

        val invited =
            post(chloe, "/api/org/invitations", """{"email":"checklist-invitee@acme.example","orgRole":"MANAGER","projects":[]}""")

        assertThat(invited.statusCode()).describedAs(invited.body()).isEqualTo(201)
        assertThat(teamStep().path("done").asBoolean()).isTrue()
        assertThat(teamStep().path("missing").size()).isZero()
    }

    private fun teamStep(): JsonNode = checklist(chloe).json().path("steps").single { it.path("id").asText() == "team" }

    @Test
    fun `an organization with local sessions is asked for an engine instead of its own agent`() {
        val orgId = acme().organization.id!!
        organizations.save(organizations.findById(orgId).get().apply { localSessions = true })

        val before = checklist(chloe).json()
        assertThat(before.path("localSessions").asBoolean()).isTrue()
        assertThat(before.path("steps").map { it.path("id").asText() }).containsExactly("profile", "connections", "project", "engine", "team")
        assertThat(before.path("steps")[3].path("done").asBoolean()).isFalse()
        assertThat(before.path("steps")[3].path("missing").map { it.asText() })
            .containsExactly("Claude API key, or an API key of Codex or Gemini")
        assertThat(before.path("steps")[3].path("others").map { it.asText() }).containsExactly("Codex", "Gemini")
        assertThat(before.path("steps")[3].path("connected").size()).isZero()

        // A new organization runs Claude by its API key: the key is what completes the step.
        orgRow(orgId, IntegrationKeys.ANTHROPIC_API_KEY, "sk-ant-api03-checklist", SettingsCategory.INTEGRATION_TOKEN)
        settings.evict()

        val after = checklist(chloe).json().path("steps")[3]
        assertThat(after.path("done").asBoolean()).isTrue()
        assertThat(after.path("claude").asBoolean()).isTrue()
        assertThat(after.path("connected").map { it.asText() }).containsExactly("Claude")
    }

    /** An organization that runs on Gemini alone has an engine: the step is done, and names it — no Claude subscription is asked for. */
    @Test
    fun `another engine's key ticks the engine step without a Claude credential`() {
        val orgId = acme().organization.id!!
        organizations.save(organizations.findById(orgId).get().apply { localSessions = true })
        orgRow(orgId, IntegrationKeys.GEMINI_API_KEY, "a-gemini-key", SettingsCategory.INTEGRATION_TOKEN)
        settings.evict()

        val step = checklist(chloe).json().path("steps").single { it.path("id").asText() == "engine" }

        assertThat(step.path("done").asBoolean()).describedAs(step.toString()).isTrue()
        assertThat(step.path("missing").size()).isZero()
        assertThat(step.path("claude").asBoolean()).isFalse()
        assertThat(step.path("connected").map { it.asText() }).containsExactly("Gemini")
    }

    /**
     * Claude API key: an organization whose Defaults for projects run Claude by an API key is asked for the key,
     * and its subscription does not tick the step; the key does.
     */
    @Test
    fun `an organization on the API key is asked for the key, and the subscription does not stand in for it`() {
        val orgId = acme().organization.id!!
        organizations.save(organizations.findById(orgId).get().apply { localSessions = true })
        // The new-organization template may have given it a default already: this one replaces it.
        settingsRows.findAllByKey(DeliverySettingKeys.ENGINE_AUTH).filter { it.orgId == orgId && it.projectId == null }.forEach(settingsRows::delete)
        orgRow(orgId, DeliverySettingKeys.ENGINE_AUTH, """{"anthropic":{"method":"apiKey"}}""", SettingsCategory.DELIVERY_SETTING)
        orgRow(orgId, IntegrationKeys.CLAUDE_CODE_OAUTH_TOKEN, "sk-ant-oat01-checklist", SettingsCategory.INTEGRATION_TOKEN)
        settings.evict()

        val claude = checklist(chloe).json().path("steps").single { it.path("id").asText() == "engine" }
        assertThat(claude.path("done").asBoolean()).isFalse()
        assertThat(claude.path("method").asText()).isEqualTo("API_KEY")
        assertThat(claude.path("missing").map { it.asText() }).containsExactly("Claude API key, or an API key of Codex or Gemini")

        orgRow(orgId, IntegrationKeys.ANTHROPIC_API_KEY, "sk-ant-api03-checklist", SettingsCategory.INTEGRATION_TOKEN)
        settings.evict()

        assertThat(
            checklist(chloe)
                .json()
                .path("steps")
                .single { it.path("id").asText() == "engine" }
                .path("done")
                .asBoolean(),
        ).isTrue()
    }

    @Test
    fun `an organization whose first project was not made is told to make one`() {
        val makeProject = organizationOnboardingService.makeProject
        organizationOnboardingService.makeProject = { _, _, _, _ -> throw IllegalStateException("not now") }
        try {
            acme()
        } finally {
            organizationOnboardingService.makeProject = makeProject
        }

        val project = checklist(chloe).json().path("steps")[2]

        assertThat(project.path("id").asText()).isEqualTo("project")
        assertThat(project.has("projectKey") && project.path("projectKey").isNull).isTrue()
        assertThat(project.has("projectName") && project.path("projectName").isNull).isTrue()
        assertThat(project.path("missing").map { it.asText() }).containsExactly("No project yet")
    }

    @Test
    fun `a member who does not manage the organization is refused`() {
        val created = acme()
        TenancyMembers(members, projectMembers, roles).join(
            users.findByEmail(dev)!!,
            created.organization.id!!,
            projects = mapOf(created.project!!.project.id!! to setOf(Roles.DEVELOPER)),
        )

        assertThat(checklist(dev).statusCode()).isEqualTo(403)
    }

    @Test
    fun `the seed organization, made before the wizard, has its checklist but is not offered it`() {
        TenancyMembers(members, projectMembers, roles).join(users.findByEmail(carl)!!, SeedTenancy.ORG_ID, manager = true)

        val response = checklist(carl)

        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)
        assertThat(response.json().path("organizationName").asText()).isEqualTo("Seed")
        assertThat(response.json().path("suggested").asBoolean()).isFalse()
    }

    /** Acme Ltd, made by Chloe through the wizard's service, from a client address of its own (the limiter counts per client). */
    private fun acme(): OrganizationCreated =
        organizationOnboardingService.create(
            chloe,
            CreateOrganizationRequest(
                name = "Acme Ltd",
                website = "https://acme.example/",
                project = NewOrganizationProject("Storefront", "storefront"),
            ),
            "checklist-${UUID.randomUUID()}",
        )

    /** What the agents step of Chloe's checklist says is missing. */
    private fun agentsMissing(): List<String> =
        checklist(chloe)
            .json()
            .path("steps")[3]
            .path("missing")
            .map { it.asText() }

    private fun agent(
        tenant: Tenant,
        name: String,
        phases: String,
    ) = TenantContext.run(tenant) {
        agents.save(
            DeliveryAgent(name = name, ownerEmail = chloe, phases = phases, tokenHash = AgentRegistryService.sha256("$name-${UUID.randomUUID()}")),
        )
    }

    private fun orgRow(
        orgId: UUID,
        key: String,
        value: String,
        category: SettingsCategory,
    ) = settingsRows.save(SettingsEntry(key = key, value = value, category = category, orgId = orgId))

    private fun projectRow(
        tenant: Tenant,
        key: String,
        value: String,
    ) = settingsRows.save(
        SettingsEntry(key = key, value = value, category = SettingsCategory.DELIVERY_SETTING, orgId = tenant.orgId, projectId = tenant.projectId),
    )

    private fun checklist(email: String): HttpResponse<String> =
        http.send(
            HttpRequest
                .newBuilder(URI("$base/api/org/checklist"))
                .header("Authorization", "Bearer ${tokens.accessTokenOf(email, users)}")
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    private fun post(
        email: String,
        path: String,
        body: String,
    ): HttpResponse<String> =
        http.send(
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Authorization", "Bearer ${tokens.accessTokenOf(email, users)}")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    private fun platformValue(key: String): String? =
        jdbc
            .queryForList(
                "SELECT value FROM settings WHERE key = ? AND org_id IS NULL AND project_id IS NULL",
                String::class.java,
                key,
            ).singleOrNull()

    private fun setPlatform(
        key: String,
        value: String?,
    ) {
        jdbc.update("UPDATE settings SET value = ? WHERE key = ? AND org_id IS NULL AND project_id IS NULL", value, key)
        settings.evict()
    }

    private fun HttpResponse<String>.json(): JsonNode = json.readTree(body())
}
