package com.synder.cruise.delivery.snapshot

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.engine.EngineId
import com.synder.cruise.delivery.engine.EngineSelector
import com.synder.cruise.delivery.execution.ExecutionSpec
import com.synder.cruise.delivery.execution.LocalPhaseExecutor
import com.synder.cruise.delivery.prompts.PromptKey
import com.synder.cruise.delivery.prompts.PromptSource
import com.synder.cruise.delivery.prompts.PromptTemplateCatalog
import com.synder.cruise.delivery.prompts.service.PromptTemplateResolverService
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.delivery.service.AgentSessionManager
import com.synder.cruise.delivery.snapshot.domain.SnapshotReason
import com.synder.cruise.delivery.snapshot.service.TaskSettingsSnapshotsService
import com.synder.cruise.security.accessTokenOf
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.settings.dto.SettingSource
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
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
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

private fun anyUuid(): UUID = ArgumentMatchers.any(UUID::class.java) ?: UUID(0, 0)

/**
 * "Also apply to running tasks", over HTTP: how many tasks under way a save of a kept key reaches, and
 * the project's value given to them — not to a task that has it set for it alone, not to one DONE or not started, not to one
 * that has the project's already; for the open project, or for every project of the organization, each compared with its own.
 * The next run of a task it reached runs on what it took. On Acme (web, api) from [TenancyFixture]: Bea manages Acme, Lena
 * leads Acme's web, Pia is its project manager, Dev develops on it — Dev owns the tasks.
 *
 * The context is IntegrationAvailabilityIntegrationTest's — a real port — so no new one starts.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class RunningTasksSettingsIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var dataSource: DataSource

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var executions: PhaseExecutionRepository

    @Autowired lateinit var taskSettingsSnapshotsService: TaskSettingsSnapshotsService

    @Autowired lateinit var engineSelector: EngineSelector

    @Autowired lateinit var promptTemplateResolverService: PromptTemplateResolverService

    @Autowired lateinit var resolver: DeliverySettingsResolver

    private val bea = "running-tasks-bea@acme.example"
    private val lena = "running-tasks-lena@acme.example"
    private val pia = "running-tasks-pia@acme.example"
    private val dev = "running-tasks-dev@acme.example"
    private val people get() = listOf(bea, lena, pia, dev)

    private lateinit var fixture: TenancyFixture
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"
    private val web get() = fixture.acmeWeb
    private val api get() = fixture.acmeApi

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "running-tasks")
        val join = TenancyMembers(members, projectMembers, roles)
        join.join(user(bea), fixture.acme.id!!, manager = true)
        join.join(user(lena), fixture.acme.id!!, projects = mapOf(web.projectId!! to setOf(Roles.LEAD)))
        join.join(user(pia), fixture.acme.id!!, projects = mapOf(web.projectId!! to setOf(Roles.PROJECT_MANAGER)))
        join.join(user(dev), fixture.acme.id!!, projects = listOf(web, api).associate { it.projectId!! to setOf(Roles.DEVELOPER) })
    }

    @AfterEach
    fun tearDown() {
        jdbc.update("DELETE FROM audit_logs WHERE org_id = ?", fixture.acme.id)
        people.forEach { jdbc.update("DELETE FROM audit_logs WHERE username = ?", it) }
        fixture.close()
        people.forEach { email -> users.findByEmail(email)?.let(users::delete) }
        resolver.evict()
    }

    /**
     * Of the open project's tasks, the ones under way that keep another Model per phase are reached; the one with
     * its own keeps it, and the rest — DONE, not started, the project's already — are not counted. The next run of a task
     * reached runs on the project's.
     */
    @Test
    fun `a project's Model per phase reaches its tasks under way that keep another, but one set for the task`() {
        setting(web, DeliverySettingKeys.MODELS_BY_PHASE, CLAUDE_OPUS)
        val kept = task(web, "RT-1")
        val own = task(web, "RT-2")
        val done = task(web, "RT-3", DeliveryPhase.DONE)
        val notStarted = task(web, "RT-4")
        listOf(kept, own, done).forEach { start(web, it) }
        TenantContext.run(web) { taskSettingsSnapshotsService.edit(tasks.findById(own).orElseThrow(), dev, 1, GEMINI, emptyList()) }
        val executor =
            LocalPhaseExecutor(sessionsThatStart(), executions, engineSelector, taskSettingsSnapshotsService = taskSettingsSnapshotsService)
        TenantContext.run(web) { executor.startForTask(spec(kept)) }
        jdbc.update("UPDATE settings SET value = ? WHERE key = ? AND project_id = ?", CODEX, DeliverySettingKeys.MODELS_BY_PHASE, web.projectId)
        resolver.evict()
        val current = task(web, "RT-5")
        start(web, current)

        val reach = call(pia, "GET", "/api/delivery/running-tasks/reach?key=${DeliverySettingKeys.MODELS_BY_PHASE}&scope=PROJECT")

        assertThat(reach.statusCode()).describedAs(reach.body()).isEqualTo(200)
        assertThat(reach.json().path("differ").asInt() to reach.json().path("setForTask").asInt()).isEqualTo(2 to 1)

        val applied = call(pia, "POST", "/api/delivery/running-tasks/apply", apply(DeliverySettingKeys.MODELS_BY_PHASE, "PROJECT"))

        assertThat(applied.statusCode()).describedAs(applied.body()).isEqualTo(200)
        assertThat(applied.json().path("applied").asInt() to applied.json().path("skipped").asInt()).isEqualTo(1 to 1)
        val taken = TenantContext.run(web) { taskSettingsSnapshotsService.current(kept) }!!
        assertThat(taken.version).isEqualTo(2)
        assertThat(taken.reason).isEqualTo(SnapshotReason.PROJECT_APPLIED)
        assertThat(taken.createdBy).isEqualTo(pia)
        assertThat(json.readValue(taken.changedKeys, List::class.java)).containsExactly(DeliverySettingKeys.MODELS_BY_PHASE)
        assertThat(TenantContext.run(web) { taskSettingsSnapshotsService.valuesOf(taken) }[DeliverySettingKeys.MODELS_BY_PHASE])
            .isEqualTo(SettingValue(CODEX, SettingSource.PROJECT))
        assertThat(versionsOf(own)).describedAs("set for the task: kept").isEqualTo(2)
        assertThat(versionsOf(done)).describedAs("DONE: not under way").isEqualTo(1)
        assertThat(versionsOf(notStarted)).describedAs("not started: nothing to apply to").isZero()
        assertThat(versionsOf(current)).describedAs("the project's already").isEqualTo(1)
        assertThat(auditSummaryOf(pia, "task settings apply to running tasks"))
            .isEqualTo("${DeliverySettingKeys.MODELS_BY_PHASE} (project): applied to 1 running task(s) (RT-1); 1 set for the task kept theirs (RT-2)")
        val again = call(pia, "GET", "/api/delivery/running-tasks/reach?key=${DeliverySettingKeys.MODELS_BY_PHASE}&scope=PROJECT").json()
        assertThat(again.path("differ").asInt() to again.path("setForTask").asInt()).isEqualTo(1 to 1)

        TenantContext.run(web) { executor.startForTask(spec(kept)) }

        assertThat(runsOf(kept)).containsExactly(Triple(EngineId.CLAUDE.id, "opus", 1), Triple(EngineId.CODEX.id, "gpt-5.5", 2))
    }

    /**
     * An organization's save reaches the tasks under way of every project, each compared with its own project — a
     * project with its own template sees nothing of it; the open project's scope alone counts only its tasks.
     */
    @Test
    fun `an organization's prompt reaches every project's tasks, each compared with its own project`() {
        template(web.projectId, PromptKey.IMPLEMENT, 1, implement("web's own"))
        val ofWeb = task(web, "RT-11")
        val ofApi = task(api, "RT-12")
        start(web, ofWeb)
        start(api, ofApi)
        template(null, PromptKey.IMPLEMENT, 1, implement("the organization's"))

        val project = call(lena, "GET", "/api/delivery/running-tasks/reach?key=IMPLEMENT&scope=PROJECT").json()
        val org = call(bea, "GET", "/api/delivery/running-tasks/reach?key=IMPLEMENT&scope=ORG").json()

        assertThat(project.path("differ").asInt()).describedAs("web reads its own template still").isZero()
        assertThat(org.path("differ").asInt() to org.path("setForTask").asInt()).isEqualTo(1 to 0)

        val applied = call(bea, "POST", "/api/delivery/running-tasks/apply", apply("IMPLEMENT", "ORG"))

        assertThat(applied.statusCode()).describedAs(applied.body()).isEqualTo(200)
        assertThat(applied.json().path("applied").asInt() to applied.json().path("skipped").asInt()).isEqualTo(1 to 0)
        val taken = TenantContext.run(api) { taskSettingsSnapshotsService.current(ofApi) }!!
        assertThat(taken.reason).isEqualTo(SnapshotReason.PROJECT_APPLIED)
        assertThat(json.readValue(taken.changedKeys, List::class.java)).containsExactly("IMPLEMENT")
        val implement = TenantContext.run(api) { promptTemplateResolverService.forTask(tasks.findById(ofApi).orElseThrow()) }[PromptKey.IMPLEMENT]
        assertThat(implement.source to implement.version).isEqualTo(PromptSource.ORG to 1)
        assertThat(versionsOf(ofWeb)).isEqualTo(1)
    }

    /** Whoever may save the key at that level — nobody else; a key no task keeps, a scope there is not — 400. */
    @Test
    fun `only whoever may save the key at that level may apply it, and a key or scope that is not one is refused`() {
        val models = DeliverySettingKeys.MODELS_BY_PHASE

        val developer = call(dev, "GET", "/api/delivery/running-tasks/reach?key=$models&scope=PROJECT")

        assertThat(developer.statusCode()).isEqualTo(403)
        assertThat(developer.json().path("message").asText())
            .isEqualTo(
                "Only a manager of the organization, or a Lead or Project Manager of the project, applies its AI engine and model to its running tasks",
            )
        assertThat(call(lena, "GET", "/api/delivery/running-tasks/reach?key=$models&scope=PROJECT").statusCode()).isEqualTo(200)
        assertThat(call(lena, "GET", "/api/delivery/running-tasks/reach?key=IMPLEMENT&scope=PROJECT").statusCode()).isEqualTo(200)
        assertThat(call(pia, "GET", "/api/delivery/running-tasks/reach?key=$models&scope=PROJECT").statusCode()).isEqualTo(200)
        assertThat(call(dev, "GET", "/api/delivery/running-tasks/reach?key=IMPLEMENT&scope=PROJECT").statusCode()).isEqualTo(403)
        assertThat(call(pia, "POST", "/api/delivery/running-tasks/apply", apply(models, "ORG")).statusCode()).isEqualTo(403)
        assertThat(call(lena, "GET", "/api/delivery/running-tasks/reach?key=IMPLEMENT&scope=ORG").statusCode()).isEqualTo(403)
        assertThat(call(bea, "GET", "/api/delivery/running-tasks/reach?key=$models&scope=ORG").statusCode()).isEqualTo(200)
        val unknown = call(bea, "GET", "/api/delivery/running-tasks/reach?key=${DeliverySettingKeys.TDD_REQUIRED}&scope=PROJECT")
        assertThat(unknown.statusCode()).isEqualTo(400)
        assertThat(unknown.json().path("message").asText()).contains("is not something a task keeps")
        assertThat(call(bea, "GET", "/api/delivery/running-tasks/reach?key=IMPLEMENT&scope=TEAM").statusCode()).isEqualTo(400)
        assertThat(call(bea, "POST", "/api/delivery/running-tasks/apply", """{"scope":"PROJECT"}""").statusCode()).isEqualTo(400)
        assertThat(call(bea, "POST", "/api/delivery/running-tasks/apply", """{"key":"IMPLEMENT"}""").statusCode()).isEqualTo(400)
    }

    private fun apply(
        key: String,
        scope: String,
    ): String = json.writeValueAsString(mapOf("key" to key, "scope" to scope))

    private fun sessionsThatStart(): AgentSessionManager {
        val sessions = mock(AgentSessionManager::class.java)
        `when`(
            sessions.startSession(
                anyUuid(),
                ArgumentMatchers.anyString(),
                ArgumentMatchers.nullable(String::class.java),
                ArgumentMatchers.anyString(),
                ArgumentMatchers.any(),
                ArgumentMatchers.anyBoolean(),
                ArgumentMatchers.anyList(),
                ArgumentMatchers.nullable(PhaseStatus::class.java),
                ArgumentMatchers.any(),
                ArgumentMatchers.any(),
            ),
        ).thenReturn(true)
        return sessions
    }

    private fun spec(task: UUID) =
        ExecutionSpec(
            kind = ExecutionKind.PHASE,
            taskId = task,
            issueKey = "RT",
            phaseKey = "IMPLEMENT",
            prompt = "do the thing",
            workingDir = null,
            repo = "core",
        )

    /** The engine, model and settings version of each of [task]'s runs, the first first. */
    private fun runsOf(task: UUID): List<Triple<String?, String?, Int?>> =
        jdbc.query(
            "SELECT engine_id, model, settings_version FROM phase_executions WHERE task_id = ? ORDER BY created_at",
            { rs, _ -> Triple(rs.getString(1), rs.getString(2), rs.getObject(3) as Int?) },
            task,
        )

    private fun versionsOf(task: UUID): Int = jdbc.queryForObject("SELECT count(*) FROM task_settings WHERE task_id = ?", Int::class.java, task)!!

    /** The summary of [username]'s latest successful [action]. */
    private fun auditSummaryOf(
        username: String,
        action: String,
    ): String =
        json
            .readTree(
                jdbc.queryForObject(
                    "SELECT details FROM audit_logs WHERE username = ? AND action = ? AND outcome = 'SUCCESS' ORDER BY \"timestamp\" DESC LIMIT 1",
                    String::class.java,
                    username,
                    action,
                ),
            ).path("summary")
            .asText()

    private fun task(
        tenant: Tenant,
        issueKey: String,
        phase: DeliveryPhase = DeliveryPhase.IMPLEMENT,
    ): UUID {
        val id =
            TenantContext.run(tenant) {
                tasks
                    .save(
                        DeliveryTask(
                            issueKey = issueKey,
                            summary = "Refunds",
                            phases = "RESEARCH,DESIGN,PLAN,IMPLEMENT,REVIEW",
                            phase = phase,
                            operatorEmail = dev,
                        ),
                    ).id!!
            }
        jdbc.update(
            "INSERT INTO delivery_repo_targets (task_id, repo, branch, project_id) VALUES (?, 'core', ?, ?)",
            id,
            "$issueKey-AI-refunds",
            tenant.projectId,
        )
        return id
    }

    /** The task's first start, as far as its settings go: version 1 of its snapshot. */
    private fun start(
        tenant: Tenant,
        task: UUID,
    ) {
        TenantContext.run(tenant) { taskSettingsSnapshotsService.ensure(tasks.findById(task).orElseThrow(), dev) }
    }

    private fun setting(
        tenant: Tenant,
        key: String,
        value: String,
    ) {
        jdbc.update(
            "INSERT INTO settings (key, value, category, encrypted, org_id, project_id) VALUES (?, ?, 'DELIVERY_SETTING', false, ?, ?)",
            key,
            value,
            tenant.orgId,
            tenant.projectId,
        )
        resolver.evict()
    }

    /** [key]'s template [version] of project [projectId] — of the organization for null. */
    private fun template(
        projectId: UUID?,
        key: PromptKey,
        version: Int,
        body: String,
    ) {
        jdbc.update(
            "INSERT INTO prompt_templates (org_id, project_id, prompt_key, version, body) VALUES (?, ?, ?, ?, ?)",
            fixture.acme.id,
            projectId,
            key.name,
            version,
            body,
        )
    }

    private fun implement(note: String) = PromptTemplateCatalog.builtin(PromptKey.IMPLEMENT) + "\nKeep it small ($note)."

    private fun user(email: String): User =
        users.save(
            User(
                email = email,
                firstName = "Running",
                lastName = "Test",
                authProvider = AuthProvider.GOOGLE,
                roles = mutableSetOf(requireNotNull(roles.findByName(Roles.USER))),
            ),
        )

    private fun call(
        email: String,
        method: String,
        path: String,
        body: String? = null,
    ): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Authorization", "Bearer ${tokens.accessTokenOf(email, users)}")
                .header("Content-Type", "application/json")
                .header("X-Cruise-Project", "web")
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.json(): JsonNode = json.readTree(body())

    private companion object {
        const val CLAUDE_OPUS = """{"IMPLEMENT":{"provider":"anthropic","model":"opus"}}"""
        const val CODEX = """{"IMPLEMENT":{"provider":"openai","model":"gpt-5.5"}}"""
        const val GEMINI = """{"IMPLEMENT":{"provider":"google","model":"gemini-2.5-pro"}}"""
    }
}
