package com.synder.cruise.security

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.audit.domain.AuditLog
import com.synder.cruise.audit.repository.AuditLogRepository
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.Chat
import com.synder.cruise.delivery.domain.DeliveryAgent
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepo
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.repository.ChatRepository
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.repository.DeliveryRepoRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.ChatSessionRunner
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.ProjectCleanup
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.tenancy.MissingTenantInspector
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.domain.OrgInvitation
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.repository.OrgInvitationRepository
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.util.ReflectionTestUtils

/**
 * A platform admin deleting an archived project over HTTP: the preview, every refusal, and a delete that leaves no row of it in
 * any project table, empties what pointed at
 * it, moves its directory aside and removes it in the background — never following a link out of it, never touching a
 * sibling's, nor the directory of a project made again with the same key — writes the cleanup's own row in the platform's
 * log, and frees a place under the cap. Its organization has no S3 connection here; the S3 side is
 * ProjectDocumentsCleanupTest's, ProjectDeletionServiceTest's and S3PhaseDocumentStoreTest's. Acme's api project is archived; Ada is
 * a platform ADMIN in no organization, Bea manages Acme. The context is AdminOrganizationsIntegrationTest's.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class AdminProjectDeleteIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var repos: DeliveryRepoRepository

    @Autowired lateinit var agents: DeliveryAgentRepository

    @Autowired lateinit var chats: ChatRepository

    @Autowired lateinit var settings: SettingsRepository

    @Autowired lateinit var logs: AuditLogRepository

    @Autowired lateinit var resolver: DeliverySettingsResolver

    @Autowired lateinit var cleanup: ProjectCleanup

    @Autowired lateinit var chatTurns: ChatSessionRunner

    @Autowired lateinit var invitations: OrgInvitationRepository

    @Autowired lateinit var dataSource: DataSource

    private val ada = "admin-delete-ada@platform.example"
    private val bea = "admin-delete-bea@acme.example"

    private lateinit var fixture: TenancyFixture
    private lateinit var reposBase: File
    private var reposBefore: String? = null
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"
    private val acme get() = fixture.acme.id!!
    private val api get() = fixture.acmeApi.projectId!!

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "admin-delete")
        user(ada, Roles.ADMIN)
        TenancyMembers(members, projectMembers, roles).join(user(bea), acme, manager = true, projects = mapOf(api to setOf(Roles.DEVELOPER)))
        projects.save(projects.findById(api).get().apply { archivedAt = Instant.now() })
        reposBase = Files.createTempDirectory("admin-delete-repos").toFile()
        reposBefore = jdbc.queryForObject("SELECT value FROM settings WHERE key = ? AND org_id IS NULL", String::class.java, REPOS)
        jdbc.update("UPDATE settings SET value = ? WHERE key = ? AND org_id IS NULL", reposBase.absolutePath, REPOS)
        resolver.evict()
    }

    @AfterEach
    fun tearDown() {
        jdbc.update("UPDATE settings SET value = ? WHERE key = ? AND org_id IS NULL", reposBefore, REPOS)
        resolver.evict()
        reposBase.deleteRecursively()
        jdbc.update("DELETE FROM audit_logs WHERE username IN (?, ?)", ada, bea)
        jdbc.update("DELETE FROM audit_logs WHERE org_id IN (?, ?)", acme, fixture.globex.id)
        listOf(ada, bea).forEach { users.findByEmail(it)?.let(users::delete) }
        fixture.close()
    }

    @Test
    fun `the preview counts what goes and names what refuses the delete`() {
        seedApi()

        val preview = get("/api/admin/organizations/$acme/projects/$api/deletion")

        assertThat(preview.path("key").asText()).isEqualTo("api")
        assertThat(preview.path("archived").asBoolean()).isTrue()
        assertThat(preview.path("counts").path("tasks").asInt()).isEqualTo(1)
        assertThat(preview.path("counts").path("repositories").asInt()).isEqualTo(1)
        assertThat(preview.path("counts").path("agents").asInt()).isEqualTo(1)
        assertThat(preview.path("counts").path("chats").asInt()).isEqualTo(1)
        assertThat(preview.path("counts").path("bugFixes").asInt()).isZero()
        assertThat(preview.path("counts").path("snapshots").asInt()).isZero()
        assertThat(preview.path("directory").asText()).isEqualTo(".projects/${fixture.acmeApi.storageKey}")
        assertThat(preview.path("blockers").size()).isZero()

        val web = get("/api/admin/organizations/$acme/projects/${fixture.acmeWeb.projectId}/deletion")
        assertThat(web.path("blockers").map { it.path("code").asText() }).containsExactly("NOT_ARCHIVED")
        val seed = get("/api/admin/organizations/${SeedTenancy.ORG_ID}/projects/${SeedTenancy.PROJECT_ID}/deletion")
        assertThat(seed.path("directory").isNull).isTrue()
        assertThat(seed.path("blockers").map { it.path("code").asText() }).contains("PROTECTED_PROJECT")
    }

    @Test
    fun `a delete is refused with its reason, and nothing goes`() {
        fun refused(
            path: String,
            status: Int,
            code: String?,
        ) {
            val response = call("DELETE", path)
            assertThat(response.statusCode()).describedAs("$path: ${response.body()}").isEqualTo(status)
            code?.let { assertThat(response.json().path("code").asText()).describedAs(path).isEqualTo(it) }
        }

        refused("/api/admin/organizations/$acme/projects/${fixture.acmeWeb.projectId}?confirm=web", 409, "NOT_ARCHIVED")
        refused("/api/admin/organizations/$acme/projects/$api?confirm=API", 400, "CONFIRMATION_MISMATCH")
        refused("/api/admin/organizations/$acme/projects/$api?confirm=%20api", 400, "CONFIRMATION_MISMATCH")
        refused("/api/admin/organizations/$acme/projects/$api", 400, "CONFIRMATION_MISMATCH")
        refused("/api/admin/organizations/$acme/projects/${fixture.globexWeb.projectId}?confirm=web", 404, null)
        refused("/api/admin/organizations/$acme/projects/${UUID.randomUUID()}?confirm=api", 404, null)
        val running = TenantContext.run(fixture.acmeApi) { tasks.save(running("ACM-9")) }
        refused("/api/admin/organizations/$acme/projects/$api?confirm=api", 409, "SESSIONS_RUNNING")
        TenantContext.run(fixture.acmeApi) { tasks.delete(running) }
        val fixing =
            jdbc.queryForObject(
                "INSERT INTO delivery_bug_fixes (task_id, bug_key, status, session_key, project_id) " +
                    "VALUES (?, 'ACM-B9', 'RUNNING', gen_random_uuid(), ?) RETURNING id",
                UUID::class.java,
                TenantContext.run(fixture.acmeApi) { tasks.save(DeliveryTask(issueKey = "ACM-8")) }.id,
                api,
            )
        refused("/api/admin/organizations/$acme/projects/$api?confirm=api", 409, "SESSIONS_RUNNING")
        jdbc.update("UPDATE delivery_bug_fixes SET status = 'DONE' WHERE id = ?", fixing)
        val chat = TenantContext.run(fixture.acmeApi) { chats.save(Chat(title = "Api's chat", repoTargets = "core", primaryRepo = "core")) }
        whileTurnRuns(chat.id!!) { refused("/api/admin/organizations/$acme/projects/$api?confirm=api", 409, "SESSIONS_RUNNING") }

        assertThat(projects.findById(api)).isPresent()
        assertThat(projects.findById(SeedTenancy.PROJECT_ID)).isPresent()
        val failure =
            jdbc.queryForMap(
                "SELECT outcome, target_id, org_id FROM audit_logs WHERE username = ? AND action = 'delete-project' LIMIT 1",
                ada,
            )
        assertThat(failure["outcome"]).isEqualTo("FAILURE")
        assertThat(failure["org_id"]).isNull()
    }

    /** The seed project's directory is the repositories' root: archived as any project may be, it is still never deleted. */
    @Test
    fun `the seed project archived is refused as protected, and the repositories' root is left as it is`() {
        val marker = File(reposBase, "core/README.md").apply { parentFile.mkdirs() }.apply { writeText("the seed project's clone") }
        val seed = "/api/admin/organizations/${SeedTenancy.ORG_ID}/projects/${SeedTenancy.PROJECT_ID}"
        assertThat(call("DELETE", "$seed?confirm=seed").json().path("code").asText()).describedAs("not archived").isEqualTo("NOT_ARCHIVED")
        jdbc.update("UPDATE projects SET archived_at = now() WHERE id = ?", SeedTenancy.PROJECT_ID)
        try {
            val refused = call("DELETE", "$seed?confirm=seed")

            assertThat(refused.statusCode()).describedAs(refused.body()).isEqualTo(409)
            assertThat(refused.json().path("code").asText()).isEqualTo("PROTECTED_PROJECT")
            assertThat(get("$seed/deletion").path("blockers").map { it.path("code").asText() }).containsExactly("PROTECTED_PROJECT")
        } finally {
            jdbc.update("UPDATE projects SET archived_at = NULL, archived_by = NULL WHERE id = ?", SeedTenancy.PROJECT_ID)
        }
        assertThat(projects.findById(SeedTenancy.PROJECT_ID)).isPresent()
        assertThat(marker).hasContent("the seed project's clone")
        assertThat(File(reposBase, DeliverySettingsResolver.PROJECTS_DIR)).doesNotExist()
    }

    @Test
    fun `an archived project is deleted with every row of it, its directory and nothing else`() {
        seedApi()
        val tables = seedEveryTable()
        val own = File(reposBase, ".projects/${fixture.acmeApi.storageKey}").apply { File(this, "core/.git").mkdirs() }
        File(own, "core/README.md").writeText("clone")
        val outside = File(reposBase, "shared-node-modules").apply { mkdirs() }
        File(outside, "keep.js").writeText("kept")
        Files.createSymbolicLink(File(own, "core/node_modules").toPath(), outside.toPath())
        val sibling = File(reposBase, ".projects/${fixture.acmeApi.storageKey}2").apply { mkdirs() }
        val web = File(reposBase, ".projects/${fixture.acmeWeb.storageKey}").apply { mkdirs() }
        val audit = logs.save(AuditLog(username = bea, action = "admin-delete-test", module = "delivery", orgId = acme, projectId = api))
        assertThat(projects.countByOrgId(acme)).isEqualTo(2)
        for (table in tables) {
            assertThat(
                jdbc.queryForObject("SELECT count(*) FROM $table WHERE project_id = ?", Long::class.java, api),
            ).describedAs("seeded: $table").isPositive()
        }

        val response = call("DELETE", "/api/admin/organizations/$acme/projects/$api?confirm=api")

        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)
        val answer = response.json()
        assertThat(answer.path("projectId").asText() to answer.path("key").asText()).isEqualTo(api.toString() to "api")
        assertThat(answer.path("name").asText()).isEqualTo("API")
        assertThat(answer.path("directory").asText()).isEqualTo("MOVED_ASIDE")
        assertThat(answer.path("documentsQueued").isNull).describedAs("Acme has no S3 connection").isTrue()
        assertThat(answer.path("documentsProblem").isNull).isTrue()
        assertThat(answer.path("cleanupInBackground").asBoolean()).isTrue()
        assertThat(response.body()).doesNotContain(reposBase.absolutePath).doesNotContain(".projects")
        assertThat(own).describedAs("moved aside in the request").doesNotExist()
        assertThat(projects.findById(api)).isEmpty()
        for (table in tables) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM $table WHERE project_id = ?", Long::class.java, api)).describedAs(table).isZero()
        }
        assertThat(jdbc.queryForObject("SELECT project_id FROM audit_logs WHERE id = ?", UUID::class.java, audit.id)).isNull()
        assertThat(jdbc.queryForObject("SELECT org_id FROM audit_logs WHERE id = ?", UUID::class.java, audit.id)).isEqualTo(acme)
        assertThat(users.findByEmail(bea)!!.lastProjectId).isNull()
        assertThat(projects.countByOrgId(acme)).describedAs("the cap counts one fewer").isEqualTo(1)
        val row =
            jdbc.queryForMap(
                "SELECT org_id, module, target_entity, target_id, details FROM audit_logs WHERE action = 'delete-project' AND username = ?",
                ada,
            )
        assertThat(row["org_id"]).isNull()
        assertThat(row["module"]).isEqualTo("platform")
        assertThat(row["target_entity"] to row["target_id"]).isEqualTo("organization" to acme.toString())
        assertThat(row["details"] as String)
            .contains("Deleted project api (API) of Acme: 1 task(s)")
            .contains("directory moved aside for removal")
            .contains("no S3 store")
            .doesNotContain(reposBase.absolutePath)

        val cleaned = awaitCleanup()

        assertThat(cleaned["outcome"]).isEqualTo("SUCCESS")
        assertThat(cleaned["org_id"]).isNull()
        assertThat(cleaned["target_entity"] to cleaned["target_id"]).isEqualTo("organization" to acme.toString())
        assertThat(cleaned["details"] as String)
            .contains("Cleanup of project API (api) finished: directory removed; no S3 store")
            .doesNotContain(reposBase.absolutePath)
        assertThat(File(reposBase, ".projects").list()!!.toList()).describedAs("no tombstone left").containsExactlyInAnyOrder(sibling.name, web.name)
        assertThat(File(outside, "keep.js")).describedAs("a link is removed, never followed").exists()
    }

    @Test
    fun `a project with no directory is deleted all the same`() {
        val response = call("DELETE", "/api/admin/organizations/$acme/projects/$api?confirm=api")

        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)
        assertThat(response.json().path("directory").asText()).isEqualTo("MISSING")
        assertThat(projects.findById(api)).isEmpty()
        assertThat(awaitCleanup()["details"] as String).contains("finished: there was no directory; no S3 store")
    }

    /**
     * The key is free again once the delete commits: a project made again with it, before the background cleanup runs, keeps
     * the directory it gets — only the tombstone the delete moved aside is removed.
     */
    @Test
    fun `a project made again with the same key before the cleanup runs keeps its own directory`() {
        val old = File(reposBase, ".projects/${fixture.acmeApi.storageKey}").apply { File(this, "core").mkdirs() }
        File(old, "core/README.md").writeText("the deleted project's clone")
        val hold = CountDownLatch(1)
        cleanup.execute { hold.await(30, TimeUnit.SECONDS) }
        try {
            assertThat(call("DELETE", "/api/admin/organizations/$acme/projects/$api?confirm=api").statusCode()).isEqualTo(200)
            projects.save(Project(orgId = acme, key = "api", name = "API again", storageKey = fixture.acmeApi.storageKey))
            File(old, "core").mkdirs()
            File(old, "core/README.md").writeText("the new project's clone")
        } finally {
            hold.countDown()
        }

        assertThat(awaitCleanup()["details"] as String).contains("directory removed")
        assertThat(File(old, "core/README.md")).hasContent("the new project's clone")
        assertThat(File(reposBase, ".projects").list()!!.toList()).containsExactly(fixture.acmeApi.storageKey)
    }

    /** One row in most of api's tables, a setting of its own, and Bea's last project. */
    private fun seedApi() {
        TenantContext.run(fixture.acmeApi) {
            tasks.save(DeliveryTask(issueKey = "ACM-1", summary = "Something of api's"))
            repos.save(DeliveryRepo(name = "core"))
            agents.save(DeliveryAgent(name = "admin-delete-agent", ownerEmail = bea, phases = "IMPLEMENT", tokenHash = "f".repeat(64)))
            chats.save(Chat(title = "Api's chat", repoTargets = "core", primaryRepo = "core", createdBy = bea))
        }
        settings.save(
            SettingsEntry(
                key = DeliverySettingKeys.REVIEWERS_BOTS,
                value = "x",
                category = SettingsCategory.DELIVERY_SETTING,
                orgId = acme,
                projectId = api,
            ),
        )
        users.updateLastProjectId(bea, api)
    }

    /**
     * One row of api's in every project table the delete's check counts that [seedApi] leaves empty — its children hanging off
     * ACM-1 and its chat — and an invitation's grant and a credit pause: the tables the check reads.
     */
    private fun seedEveryTable(): List<String> {
        val task = jdbc.queryForObject("SELECT id FROM delivery_tasks WHERE project_id = ? AND issue_key = 'ACM-1'", UUID::class.java, api)
        val chat = jdbc.queryForObject("SELECT id FROM chats WHERE project_id = ?", UUID::class.java, api)

        fun insert(
            sql: String,
            vararg args: Any,
        ): UUID = jdbc.queryForObject("$sql RETURNING id", UUID::class.java, *args)!!
        insert("INSERT INTO chat_messages (chat_id, role, content, project_id) VALUES (?, 'USER', 'hello', ?)", chat!!, api)
        insert("INSERT INTO delivery_repo_targets (task_id, repo, branch, project_id) VALUES (?, 'core', 'ACM-1', ?)", task!!, api)
        insert("INSERT INTO delivery_phase_timings (task_id, phase, project_id) VALUES (?, 'PLAN', ?)", task, api)
        insert("INSERT INTO delivery_feedback (task_id, phase, comment, project_id) VALUES (?, 'PLAN', 'more', ?)", task, api)
        insert("INSERT INTO delivery_insights (task_id, phase, source, summary, project_id) VALUES (?, 'PLAN', 'AGENT', 'x', ?)", task, api)
        insert(
            "INSERT INTO delivery_qa_clarifications (task_id, phase, round_no, question, asked_at, project_id) VALUES (?, 'QA', 1, 'why', now(), ?)",
            task,
            api,
        )
        insert(
            "INSERT INTO delivery_task_log_archive (task_id, phase, epoch, reason, log_text, log_length, project_id) " +
                "VALUES (?, 'PLAN', 1, 'RESTART', 'log', 3, ?)",
            task,
            api,
        )
        insert(
            "INSERT INTO jira_handovers (task_id, phase, trigger_kind, requested_by, state, started_at, project_id) " +
                "VALUES (?, 'REVIEW', 'AUTO', 'bea', 'DONE', now(), ?)",
            task,
            api,
        )
        val snapshot =
            insert(
                "INSERT INTO source_snapshots (task_id, number, status, trigger_kind, requested_by, queued_at, project_id) " +
                    "VALUES (?, 1, 'READY', 'AUTO', 'bea', now(), ?)",
                task,
                api,
            )
        insert(
            "INSERT INTO source_items (snapshot_id, source_id, kind, status, reason, loaded_by, project_id) " +
                "VALUES (?, 'jira:ACM-1', 'JIRA', 'LOADED', 'r', 'bea', ?)",
            snapshot,
            api,
        )
        jdbc.update("INSERT INTO task_snapshot_reading (task_id, chosen_by, project_id) VALUES (?, 'bea', ?)", task, api)
        insert("INSERT INTO research_conflicts (task_id, conflicts, found_by, project_id) VALUES (?, '[]', 'bea', ?)", task, api)
        insert("INSERT INTO task_bugs (task_id, bug_key, summary, source, project_id) VALUES (?, 'ACM-2', 'Totals wrong', 'PERSON', ?)", task, api)
        jdbc.update("INSERT INTO task_key_sequences (project_id, last_number) VALUES (?, 2)", api)
        insert(
            "INSERT INTO task_links (task_id, provider, external_id, is_primary, project_id) VALUES (?, 'GITHUB', 'acme/core#1', true, ?)",
            task,
            api,
        )
        insert("INSERT INTO task_link_rejections (task_id, provider, external_id, project_id) VALUES (?, 'JIRA', 'ACM-9', ?)", task, api)
        insert(
            "INSERT INTO task_settings (task_id, project_id, version, reason, setting_values, prompts) VALUES (?, ?, 1, 'START', '{}', '{}')",
            task,
            api,
        )
        insert("INSERT INTO task_prompts (task_id, project_id, prompt_key, version, body) VALUES (?, ?, 'IMPLEMENT', 1, 'Do it.')", task, api)
        insert("INSERT INTO task_slack_channels (task_id, project_id, channel_id, channel_name) VALUES (?, ?, 'G1', 'acm-1')", task, api)
        insert(
            "INSERT INTO slack_questions (task_id, project_id, kind, ref_id, channel_id, message_ts, asked_at) " +
                "VALUES (?, ?, 'RESEARCH', gen_random_uuid(), 'G1', '1.0', now())",
            task,
            api,
        )
        val fix =
            insert(
                "INSERT INTO delivery_bug_fixes (task_id, bug_key, status, session_key, project_id) VALUES (?, 'ACM-B1', 'DONE', gen_random_uuid(), ?)",
                task,
                api,
            )
        insert(
            "INSERT INTO delivery_bug_fix_prs (bug_fix_id, repo, fix_branch, base_branch, project_id) VALUES (?, 'core', 'fix', 'main', ?)",
            fix,
            api,
        )
        insert("INSERT INTO delivery_bug_fix_feedback (bug_fix_id, source, comment, project_id) VALUES (?, 'HUMAN', 'again', ?)", fix, api)
        val execution =
            insert("INSERT INTO phase_executions (kind, issue_key, phase_key, state, project_id) VALUES ('TASK', 'ACM-1', 'PLAN', 'DONE', ?)", api)
        insert("INSERT INTO session_prompts (execution_id, prompt, project_id) VALUES (?, 'the prompt', ?)", execution, api)
        insert("INSERT INTO prompt_templates (org_id, project_id, prompt_key, version, body) VALUES (?, ?, 'PROJECT_RULES', 1, 'rules')", acme, api)
        val invitation =
            invitations.save(
                OrgInvitation(
                    orgId = acme,
                    email = "admin-delete-invitee@acme.example",
                    tokenHash = "9".repeat(64),
                    expiresAt = Instant.now().plusSeconds(3600),
                ),
            )
        jdbc.update("INSERT INTO org_invitation_projects (invitation_id, project_id) VALUES (?, ?)", invitation.id, api)
        jdbc.update("INSERT INTO claude_credit_pauses (org_id, project_id, token_fingerprint) VALUES (?, ?, 'admin-delete')", acme, api)
        return MissingTenantInspector.TABLES +
            listOf("settings", "project_members", "org_invitation_projects", "claude_credit_pauses", "prompt_templates", "task_key_sequences")
    }

    /** The cleanup's own row in the platform's log, once the background has written it. */
    private fun awaitCleanup(): Map<String, Any?> {
        val query = "SELECT outcome, org_id, target_entity, target_id, details FROM audit_logs WHERE username = ? AND action = ?"
        await().atMost(Duration.ofSeconds(20)).until { jdbc.queryForList(query, ada, ProjectCleanup.CLEANUP_ACTION).isNotEmpty() }
        return jdbc.queryForList(query, ada, ProjectCleanup.CLEANUP_ACTION).single()
    }

    /** Runs [block] while a chat turn of [chat] is live — as the runner knows one, by its process. */
    private fun whileTurnRuns(
        chat: UUID,
        block: () -> Unit,
    ) {
        @Suppress("UNCHECKED_CAST")
        val active = ReflectionTestUtils.getField(chatTurns, "active") as MutableMap<UUID, Process>
        active[chat] = mock(Process::class.java)
        try {
            block()
        } finally {
            active.remove(chat)
        }
    }

    private fun running(issueKey: String) =
        DeliveryTask(issueKey = issueKey).apply {
            phase = DeliveryPhase.IMPLEMENT
            phaseStatus = PhaseStatus.RUNNING
        }

    private fun get(path: String): JsonNode {
        val response = call("GET", path)
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)
        return response.json()
    }

    private fun call(
        method: String,
        path: String,
    ): HttpResponse<String> =
        http.send(
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Authorization", "Bearer ${tokens.accessTokenOf(ada, users)}")
                .method(method, HttpRequest.BodyPublishers.noBody())
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    private fun HttpResponse<String>.json(): JsonNode = json.readTree(body())

    private fun user(
        email: String,
        vararg onAccount: String,
    ): User {
        val held = (listOf(Roles.USER) + onAccount).map { requireNotNull(roles.findByName(it)) }.toMutableSet()
        return users.save(User(email = email, firstName = "Del", lastName = "Ete", authProvider = AuthProvider.GOOGLE, roles = held))
    }

    private companion object {
        const val REPOS = DeliverySettingKeys.REPOS_BASE_PATH
    }
}
