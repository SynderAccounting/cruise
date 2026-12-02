package com.synder.cruise.delivery.external

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryAgent
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.domain.TaskTracker
import com.synder.cruise.delivery.external.service.AgentRegistryService
import com.synder.cruise.delivery.external.service.EXTERNAL_WORKER_ID
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.security.accessTokenOf
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.skills.domain.PhaseSkillMapping
import com.synder.cruise.skills.domain.Skill
import com.synder.cruise.skills.domain.SkillCollection
import com.synder.cruise.skills.domain.SkillMode
import com.synder.cruise.skills.domain.SkillSourceType
import com.synder.cruise.skills.domain.SkillStatus
import com.synder.cruise.skills.repository.ProjectPhaseSkillRepository
import com.synder.cruise.skills.repository.SkillCollectionRepository
import com.synder.cruise.skills.repository.SkillRepository
import com.synder.cruise.skills.service.CollectionFiles
import com.synder.cruise.skills.service.SkillDirectories
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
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
 * External agents say what skills they have, on a claim and on a heartbeat, through their own tokens: the task's log says,
 * as an agent claims a phase that runs with skills, whether it has the ones the phase uses, and the Agents tab shows each
 * agent against the skills the project gives its phases. Acme's web gives Implement investigate (offered) and review
 * (required), and Plan investigate. The application context is WebSocketTenancyIntegrationTest's, so no new one starts.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class AgentSkillsIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var agents: DeliveryAgentRepository

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var executions: PhaseExecutionRepository

    @Autowired lateinit var collections: SkillCollectionRepository

    @Autowired lateinit var skills: SkillRepository

    @Autowired lateinit var mappings: ProjectPhaseSkillRepository

    @Autowired lateinit var directories: SkillDirectories

    @Autowired lateinit var settings: DeliverySettingsResolver

    @Autowired lateinit var dataSource: DataSource

    @TempDir lateinit var repos: File

    private val dev = "agent-skills-dev@acme.example"

    private lateinit var fixture: TenancyFixture
    private var reposBasePath: String? = null
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    private val acme get() = fixture.acme.id!!
    private val web get() = fixture.acmeWeb.projectId!!

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "agent-skills")
        val user =
            users.save(
                User(
                    email = dev,
                    authProvider = AuthProvider.GOOGLE,
                    emailVerifiedAt = Instant.now(),
                    roles = mutableSetOf(requireNotNull(roles.findByName(Roles.USER))),
                ),
            )
        TenancyMembers(members, projectMembers, roles).join(user, acme, projects = mapOf(web to setOf(Roles.DEVELOPER)))
        reposBasePath = jdbc.queryForObject("SELECT value FROM settings WHERE key = ? AND org_id IS NULL", String::class.java, REPOS)
        pointTheRepositoriesAt(repos.absolutePath)
        setting(DeliverySettingKeys.GITHUB_ORG, "acme", projectId = null)
        setting(DeliverySettingKeys.BASE_BRANCH, "main", projectId = web)
        settings.evict()
        val gstack = collection()
        val (investigate, review) = skill(gstack, "investigate") to skill(gstack, "review")
        place(gstack, setOf("investigate", "review"))
        mappings.replace(
            acme,
            web,
            listOf(
                PhaseSkillMapping(DeliveryPhase.IMPLEMENT, investigate.id!!, SkillMode.OFFER),
                PhaseSkillMapping(DeliveryPhase.IMPLEMENT, review.id!!, SkillMode.REQUIRE),
                PhaseSkillMapping(DeliveryPhase.PLAN, investigate.id!!, SkillMode.OFFER),
            ),
        )
    }

    @AfterEach
    fun tearDown() {
        pointTheRepositoriesAt(reposBasePath)
        jdbc.update("DELETE FROM phase_executions WHERE issue_key LIKE 'AGS-%'")
        fixture.close()
        users.findByEmail(dev)?.let(users::delete)
    }

    @Test
    fun `an agent says what it has on its claim and heartbeats, its claim's log line names what it lacks, and the tab shows it`() {
        val token = agent("skills-bot", "IMPLEMENT,PLAN")
        val (taskId, run) = waitingRun("AGS-1", skillsOn = true)

        val claimed =
            agentCall(
                token,
                "POST",
                "/api/agent/executions/$run/claim",
                """{"engine": "anthropic", "skills": ["Investigate", "", "plan\u0007ner"]}""",
            )

        assertThat(claimed.statusCode()).describedAs(claimed.body()).isEqualTo(200)
        assertThat(logOf(taskId)).contains("--- This agent lacks review for Implement: the phase runs without it ---\n")
        val row = jdbc.queryForMap("SELECT reported_skills, reported_engine, skills_reported_at FROM delivery_agents WHERE name = 'skills-bot'")
        assertThat(row["reported_skills"]).isEqualTo("Investigate\nplanner")
        assertThat(row["reported_engine"]).isEqualTo("anthropic")
        assertThat(row["skills_reported_at"]).isNotNull()

        val claimToken =
            claimed
                .json()
                .path("lease")
                .path("claimToken")
                .asText()
        val beat =
            agentCall(
                token,
                "POST",
                "/api/agent/executions/$run/heartbeat",
                """{"claimToken": "$claimToken", "skills": ["investigate", "superpowers:REVIEW"]}""",
            )
        assertThat(beat.statusCode()).describedAs(beat.body()).isEqualTo(200)

        val listed = listedAgent("skills-bot").path("skills")
        assertThat(listed.path("engine").asText()).describedAs("a field left out keeps its value").isEqualTo("anthropic")
        assertThat(listed.path("used").asInt()).isEqualTo(2)
        assertThat(listed.path("missing").size()).isZero()
        assertThat(listed.path("reportedAt").isNull).isFalse()
        val (other, otherRun) = waitingRun("AGS-2", skillsOn = true)
        agentCall(token, "POST", "/api/agent/executions/$otherRun/claim")
        assertThat(logOf(other)).describedAs("what it said before").contains("--- This agent has the 2 skills Implement uses ---\n")
    }

    @Test
    fun `an agent on Codex says its engine alone, and one that says nothing claims as it always did`() {
        val token = agent("codex-bot", "IMPLEMENT")
        assertThat(listedAgent("codex-bot").path("skills").path("reportedAt").isNull).isTrue()
        val (taskId, run) = waitingRun("AGS-3", skillsOn = true)

        val claimed = agentCall(token, "POST", "/api/agent/executions/$run/claim")

        assertThat(claimed.statusCode()).describedAs(claimed.body()).isEqualTo(200)
        assertThat(logOf(taskId)).contains("--- This agent has not reported its skills ---\n")
        val claimToken =
            claimed
                .json()
                .path("lease")
                .path("claimToken")
                .asText()
        assertThat(
            agentCall(token, "POST", "/api/agent/executions/$run/heartbeat", """{"claimToken": "$claimToken", "engine": "openai"}""").statusCode(),
        ).isEqualTo(200)
        val listed = listedAgent("codex-bot").path("skills")
        assertThat(listed.path("engine").asText()).isEqualTo("openai")
        assertThat(listed.path("reportedAt").isNull).isFalse()
        assertThat(
            listed
                .path("missing")
                .single()
                .path("phase")
                .asText(),
        ).isEqualTo("IMPLEMENT")
        assertThat(
            listed
                .path("missing")
                .single()
                .path("skills")
                .map { it.asText() },
        ).containsExactly("investigate", "review")

        val (quiet, quietRun) = waitingRun("AGS-4", skillsOn = false)
        assertThat(agentCall(token, "POST", "/api/agent/executions/$quietRun/claim").statusCode()).isEqualTo(200)
        assertThat(logOf(quiet).orEmpty()).describedAs("a phase without skills gets no line").doesNotContain("This agent")
    }

    /** Agent [name] of Acme's web, serving [phases] and owned by Dev; its token. */
    private fun agent(
        name: String,
        phases: String,
    ): String {
        val token = AgentRegistryService.generateToken()
        TenantContext.run(fixture.acmeWeb) {
            agents.save(DeliveryAgent(name = name, ownerEmail = dev, phases = phases, tokenHash = AgentRegistryService.sha256(token)))
        }
        return token
    }

    /** A Cruise task [key] in a running Implement, its skills on when [skillsOn], and its run waiting for an agent; both ids. */
    private fun waitingRun(
        key: String,
        skillsOn: Boolean,
    ): Pair<UUID, UUID> =
        TenantContext.run(fixture.acmeWeb) {
            val task =
                tasks.save(
                    DeliveryTask(
                        issueKey = key,
                        summary = "An agent's task",
                        phases = "PLAN,IMPLEMENT,REVIEW",
                        phase = DeliveryPhase.IMPLEMENT,
                        phaseStatus = PhaseStatus.RUNNING,
                        tracker = TaskTracker.NONE,
                    ).apply { skillPhases = if (skillsOn) "IMPLEMENT" else "" },
                )
            val run =
                executions.save(
                    PhaseExecution(
                        taskId = task.id,
                        kind = ExecutionKind.PHASE,
                        issueKey = key,
                        phaseKey = DeliveryPhase.IMPLEMENT.name,
                        workerId = EXTERNAL_WORKER_ID,
                        state = ExecutionState.PENDING,
                    ),
                )
            task.id!! to run.id!!
        }

    private fun logOf(taskId: UUID): String? = jdbc.queryForObject("SELECT log_output FROM delivery_tasks WHERE id = ?", String::class.java, taskId)

    /** Agent [name] as Dev's Agents tab lists it. */
    private fun listedAgent(name: String): JsonNode {
        val listed = userCall("GET", "/api/delivery/agents")
        assertThat(listed.statusCode()).describedAs(listed.body()).isEqualTo(200)
        return listed.json().first { it.path("name").asText() == name }
    }

    private fun place(
        collection: SkillCollection,
        names: Set<String>,
    ) {
        val library = directories.library(acme).apply { mkdirs() }.toPath()
        val files =
            File(repos, "prepared-${UUID.randomUUID()}").apply {
                names.forEach { File(this, "$it/SKILL.md").apply { parentFile.mkdirs() }.writeText("---\nname: $it\n---\n") }
            }
        CollectionFiles.swap(library, collection.id, files.toPath()) {}
    }

    private fun collection(): SkillCollection =
        collections.saveAndFlush(
            SkillCollection(
                id = UUID.randomUUID(),
                orgId = acme,
                name = "gstack",
                sourceType = SkillSourceType.GITHUB,
                sourceUrl = "https://github.com/acme/gstack",
                status = SkillStatus.READY,
                installedBy = dev,
            ),
        )

    private fun skill(
        collection: SkillCollection,
        name: String,
    ): Skill =
        skills.saveAndFlush(
            Skill(
                orgId = acme,
                collectionId = collection.id,
                name = name,
                description = "What $name does.",
                path = name,
                hasScripts = false,
                status = SkillStatus.READY,
            ),
        )

    private fun setting(
        key: String,
        value: String,
        projectId: UUID?,
    ) {
        jdbc.update(
            "INSERT INTO settings (key, value, category, org_id, project_id) VALUES (?, ?, 'DELIVERY_SETTING', ?, ?)",
            key,
            value,
            acme,
            projectId,
        )
    }

    private fun agentCall(
        token: String,
        method: String,
        path: String,
        body: String? = null,
    ): HttpResponse<String> = send(token, method, path, body, project = null)

    private fun userCall(
        method: String,
        path: String,
    ): HttpResponse<String> = send(tokens.accessTokenOf(dev, users), method, path, body = null, project = web)

    private fun send(
        bearer: String,
        method: String,
        path: String,
        body: String?,
        project: UUID?,
    ): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Authorization", "Bearer $bearer")
                .header("Content-Type", "application/json")
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        project?.let { request.header("X-Cruise-Project", it.toString()) }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.json(): JsonNode = json.readTree(body())

    private fun pointTheRepositoriesAt(path: String?) {
        jdbc.update("UPDATE settings SET value = ? WHERE key = ? AND org_id IS NULL", path, REPOS)
        settings.evict()
    }

    private companion object {
        const val REPOS = DeliverySettingKeys.REPOS_BASE_PATH
    }
}
