package com.synder.cruise.tenancy

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.ChatMessage
import com.synder.cruise.delivery.domain.ChatMessageRole
import com.synder.cruise.delivery.domain.DeliveryAgent
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.domain.isQaPhase
import com.synder.cruise.delivery.engine.ClaudeCredentials
import com.synder.cruise.delivery.engine.ClaudeCreditPauses
import com.synder.cruise.delivery.engine.ClaudeProcessEnvironment
import com.synder.cruise.delivery.engine.ClaudeSubscription
import com.synder.cruise.delivery.engine.ClaudeSubscriptions
import com.synder.cruise.delivery.engine.EngineId
import com.synder.cruise.delivery.external.service.AgentRegistryService
import com.synder.cruise.delivery.external.service.PhaseExecutorPolicyService
import com.synder.cruise.delivery.repository.ChatMessageRepository
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.AgentSessionManager
import com.synder.cruise.delivery.service.AgentsFileService
import com.synder.cruise.delivery.service.ChatService
import com.synder.cruise.delivery.service.DeliveryPhasesResolver
import com.synder.cruise.delivery.service.DeliveryQueueService
import com.synder.cruise.delivery.service.DeliveryService
import com.synder.cruise.delivery.service.JiraHandoverService
import com.synder.cruise.delivery.service.LocalSessionPolicy
import com.synder.cruise.delivery.service.LocalSessionRefused
import com.synder.cruise.delivery.service.QaFeature
import com.synder.cruise.delivery.service.SessionSink
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.security.accessTokenOf
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.repository.SettingsRepository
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.util.AopTestUtils

/**
 * Organization B, end to end: TenancyFixture's Acme, made as every
 * organization but the seed organization is — `local_sessions = false`, `qa_enabled = false` — with its projects web and api. Bea
 * manages Acme. Its phases go to its own agents unless a project says local — web does, so its starts meet
 * the gate: every local start is refused with the gate's sentence and leaves nothing behind; the queue holds Acme's
 * task without counting a failure; every QA endpoint, the QA agents and the QA settings answer 409; every Acme task is
 * dev-tested; and a project's own Claude token signs in its runs while its sibling uses the organization's.
 *
 * The application context is WebSocketTenancyIntegrationTest's — a real port — so no new one starts.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class OrganizationGatesIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var agents: DeliveryAgentRepository

    @Autowired lateinit var messages: ChatMessageRepository

    @Autowired lateinit var settingsRows: SettingsRepository

    @Autowired lateinit var resolver: DeliverySettingsResolver

    @Autowired lateinit var deliveryService: DeliveryService

    @Autowired lateinit var deliveryQueueService: DeliveryQueueService

    @Autowired lateinit var chatService: ChatService

    @Autowired lateinit var agentsFileService: AgentsFileService

    @Autowired lateinit var sessions: AgentSessionManager

    @Autowired lateinit var phasesResolver: DeliveryPhasesResolver

    @Autowired lateinit var jiraHandoverService: JiraHandoverService

    @Autowired lateinit var claudeEnvironment: ClaudeProcessEnvironment

    @Autowired lateinit var pauses: ClaudeCreditPauses

    @Autowired lateinit var localSessionPolicy: LocalSessionPolicy

    @Autowired lateinit var qaFeature: QaFeature

    @Autowired lateinit var phaseExecutorPolicyService: PhaseExecutorPolicyService

    @Autowired lateinit var dataSource: DataSource

    @TempDir lateinit var repos: File

    private val boss = "gates-boss@acme.example"
    private val agentToken = AgentRegistryService.generateToken()

    private lateinit var fixture: TenancyFixture
    private lateinit var task: DeliveryTask
    private var basePath: String? = null
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private val web get() = fixture.acmeWeb
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "org-gates")
        val bea = users.save(User(email = boss, firstName = "Bea", lastName = "Boss", authProvider = AuthProvider.GOOGLE, roles = held()))
        TenancyMembers(members, projectMembers, roles).join(bea, fixture.acme.id!!, manager = true)
        // web's repositories root, with core cloned: a phase start gets past "not initialized" to the gate.
        basePath = jdbc.queryForObject("SELECT value FROM settings WHERE key = ? AND org_id IS NULL", String::class.java, REPOS_BASE)
        jdbc.update("UPDATE settings SET value = ? WHERE key = ? AND org_id IS NULL", repos.absolutePath, REPOS_BASE)
        resolver.evict()
        File(repos, ".projects/${web.storageKey}/core/.git").mkdirs()
        // web keeps IMPLEMENT here, so its starts meet the local-session gate: Acme's default would hand them to its agents.
        projectRow(DeliverySettingKeys.IMPLEMENT_EXECUTOR, "local")
        // Its primary repository: no phase starts without one, and these starts are about the gate.
        projectRow(DeliverySettingKeys.PRIMARY_REPO, "core")
        // Nor without its base branch.
        projectRow(DeliverySettingKeys.BASE_BRANCH, "main")
        task =
            TenantContext.run(web) {
                val saved =
                    tasks.save(
                        DeliveryTask(
                            issueKey = "GATE-1",
                            summary = "s",
                            phases = "IMPLEMENT,REVIEW",
                            phase = DeliveryPhase.IMPLEMENT,
                            phaseStatus = PhaseStatus.PENDING,
                        ),
                    )
                saved.repoTargets.add(DeliveryRepoTarget(taskId = saved.id!!, repo = "core", branch = "GATE-1-AI"))
                tasks.save(saved)
            }
    }

    @AfterEach
    fun tearDown() {
        SecurityContextHolder.clearContext()
        jdbc.update("UPDATE settings SET value = ? WHERE key = ? AND org_id IS NULL", basePath, REPOS_BASE)
        resolver.evict()
        // The refused requests are audited in Acme: gone before Acme is (TenancyMigrationIntegrationTest checks no audit row is left without one).
        jdbc.update("DELETE FROM audit_logs WHERE org_id IN (?, ?)", fixture.acme.id, fixture.globex.id)
        users.findByEmail(boss)?.let(users::delete)
        fixture.close()
    }

    @Test
    fun `an organization without local sessions starts nothing here, writes nothing, and says where its work goes`() {
        val refused = "Sessions of Acme do not run on this server — give the phase to your own agent (Settings → Agents)"
        val id = task.id!!

        call("POST", "/api/delivery/$id/start-phase").let {
            assertThat(it.statusCode()).isEqualTo(409)
            assertThat(it.json().path("message").asText()).isEqualTo(refused)
        }
        // Queued by hand, it would wait for good — Enqueue says why instead.
        assertThat(call("POST", "/api/delivery/$id/enqueue").let { it.statusCode() to message(it) }).isEqualTo(409 to refused)
        TenantContext.run(web) { tasks.findById(id).orElseThrow() }.let {
            assertThat(it.phaseStatus).isEqualTo(PhaseStatus.PENDING)
            assertThat(it.startRequestedAt).isNull()
            assertThat(it.queued).isFalse()
        }
        assertThat(call("POST", "/api/delivery/$id/chat/messages", """{"content":"hi"}""").let { it.statusCode() to message(it) })
            .isEqualTo(409 to refused)
        // Every local-only action a person presses answers 409 with the gate's sentence.
        projectRow(DeliverySettingKeys.TARGET_REPOS, """["core"]""")
        val standalone = call("POST", "/api/chat", """{"title":"an idea","repos":["core"]}""").json().path("id").asText()
        TenantContext.run(web) {
            messages.save(ChatMessage(chatId = UUID.fromString(standalone), role = ChatMessageRole.ASSISTANT, content = "an idea"))
        }
        listOf(
            call("POST", "/api/chat/$standalone/messages", """{"content":"hi"}"""),
            call("POST", "/api/chat/$standalone/summary"),
            call("POST", "/api/delivery/repos/core/agents-file"),
            call("POST", "/api/delivery/repos/init"),
            call("POST", "/api/delivery/repos/refresh"),
        ).forEach { assertThat(it.statusCode() to message(it)).describedAs(it.uri().path).isEqualTo(409 to refused) }
        // A document's Summary runs Claude with no tool, here too — on the organization's own subscription,
        // which Acme has not set.
        assertThat(call("POST", "/api/delivery/$id/docs/research/summary?repo=core").let { it.statusCode() to message(it) })
            .isEqualTo(409 to ClaudeSubscriptions.REQUIRED)

        asBoss {
            val chat = chatService.getOrCreateForTask(id)
            messages.save(ChatMessage(chatId = UUID.fromString(chat.id), role = ChatMessageRole.ASSISTANT, content = "an idea"))
            assertThatThrownBy { chatService.generateSummary(UUID.fromString(chat.id)) }.isInstanceOf(LocalSessionRefused::class.java)
            assertThatThrownBy { agentsFileService.start("core") }.isInstanceOf(LocalSessionRefused::class.java).hasMessage(refused)
            val log = StringBuilder()
            assertThat(sessions.startSessionWithSink(sink(log), "p", "IMPLEMENT")).isFalse()
            assertThat(log.toString()).contains("ERROR: $refused")
            assertThat(sessions.getActiveSessionCount()).isZero()
        }
    }

    /**
     * The gate's two optional dependencies of DeliveryService are injected — null, they would silently let
     * every local start through and give every task its QA phases back.
     */
    @Test
    fun `Spring gives DeliveryService the local-session gate and the QA feature`() {
        val target = AopTestUtils.getUltimateTargetObject<DeliveryService>(deliveryService)
        val field = { name: String ->
            DeliveryService::class.java
                .getDeclaredField(name)
                .apply { isAccessible = true }
                .get(target)
        }

        assertThat(field("localSessions")).isSameAs(localSessionPolicy)
        assertThat(field("qa")).isSameAs(qaFeature)
    }

    /**
     * With nothing set, an organization without local sessions sends analysis and IMPLEMENT to its own agents —
     * api, and the card's Default says so — while web's own `local` still wins; the seed organization's default stays local.
     */
    @Test
    fun `an organization without local sessions sends its phases to its own agents unless a project keeps them here`() {
        val ofApi = TenantContext.run(fixture.acmeApi) { phaseExecutorPolicyService.defaults() }
        val ofWeb = TenantContext.run(web) { phaseExecutorPolicyService.defaults() }

        assertThat(ofApi).containsEntry(DeliveryPhase.IMPLEMENT, "external").containsEntry(DeliveryPhase.RESEARCH, "external")
        assertThat(ofWeb).containsEntry(DeliveryPhase.IMPLEMENT, "local").containsEntry(DeliveryPhase.RESEARCH, "external")
        assertThat(TenantContext.run(TestTenancy.SEED) { phaseExecutorPolicyService.defaults() }.values).containsOnly("local")
        assertThat(
            call("GET", "/api/delivery/config")
                .json()
                .path("executorDefaults")
                .path("IMPLEMENT")
                .asText(),
        ).isEqualTo("local")
        organizations.save(fixture.acme.apply { localSessions = true })
        assertThat(TenantContext.run(fixture.acmeApi) { phaseExecutorPolicyService.defaults() }.values).containsOnly("local")
    }

    @Test
    fun `the queue leaves a task it may not start queued and counts no failed start, whatever the reason`() {
        val id = task.id!!
        TenantContext.run(web) {
            val queued = tasks.findById(id).orElseThrow()
            queued.queued = true
            queued.queuedAt = Instant.now()
            tasks.save(queued)
        }

        TenantContext.run(web) { deliveryQueueService.processQueue() }
        TenantContext.run(web) { deliveryQueueService.processQueue() }

        val sentence = "Sessions of Acme do not run on this server — give the phase to your own agent (Settings → Agents)"
        TenantContext.run(web) { tasks.findById(id).orElseThrow() }.let {
            assertThat(it.queued).isTrue()
            assertThat(it.queueStartFailures).isZero()
            assertThat(it.phaseStatus).isEqualTo(PhaseStatus.PENDING)
            // Why it waits, once in its log, and on its card.
            assertThat(tasks.logOf(id).orEmpty().split("Queued, not started: $sentence")).hasSize(2)
        }
        assertThat(call("GET", "/api/delivery/$id").json().path("queueHold").asText()).isEqualTo(sentence)
        // Why it waits, as the queue asks it: no local sessions; with them, no Claude subscription; with one, nothing.
        val why = { TenantContext.run(web) { deliveryService.localStartRefusal(tasks.findById(id).orElseThrow()) } }
        assertThat(why()).startsWith("Sessions of Acme do not run on this server")
        organizations.save(fixture.acme.apply { localSessions = true })
        assertThat(why()).isEqualTo(ClaudeSubscriptions.REQUIRED)
        orgRow(IntegrationKeys.CLAUDE_CODE_OAUTH_TOKEN, "sk-ant-oat01-acme")
        assertThat(why()).isNull()
    }

    /**
     * The seed organization's queue is as it was — Enqueue takes its task, the gate lets it start, and its card
     * names no hold while it waits for a slot.
     */
    @Test
    fun `a task of the seed organization is queued by hand as before, and its card names no hold`() {
        val seed = TestTenancy.SEED
        val id =
            TenantContext.run(seed) {
                val saved =
                    tasks.save(
                        DeliveryTask(
                            issueKey = "GATE-CB-1",
                            summary = "s",
                            phases = "IMPLEMENT,REVIEW",
                            phase = DeliveryPhase.IMPLEMENT,
                            phaseStatus = PhaseStatus.PENDING,
                        ),
                    )
                saved.repoTargets.add(DeliveryRepoTarget(taskId = saved.id!!, repo = "core", branch = "GATE-CB-1-AI"))
                tasks.save(saved).id!!
            }
        try {
            SeedOrgClaude.subscribed(settingsRows) {
                TenantContext.run(seed) {
                    deliveryQueueService.enqueueByHand(id)
                    val queued = tasks.findById(id).orElseThrow()
                    assertThat(queued.queued).isTrue()
                    assertThat(deliveryService.localStartRefusal(queued)).isNull()
                    assertThat(deliveryService.getById(id).queueHold).isNull()
                }
            }
        } finally {
            TenantContext.run(seed) { tasks.deleteById(id) }
        }
    }

    /**
     * Acme with local sessions, whose Claude subscription ran out of credit. A start in web is a 409 with the
     * pause's sentence and writes nothing; the queue holds web's task and counts no failed start; api, on a token of its
     * own, is not held; a manager's resume lets web start again.
     */
    @Test
    fun `a Claude subscription out of credit holds its projects' starts until it is resumed, and only on that token`() {
        organizations.save(fixture.acme.apply { localSessions = true })
        orgRow(IntegrationKeys.CLAUDE_CODE_OAUTH_TOKEN, "sk-ant-oat01-acme")
        settingsRows.save(
            SettingsEntry(
                IntegrationKeys.CLAUDE_CODE_OAUTH_TOKEN,
                "sk-ant-oat01-acme-api",
                SettingsCategory.INTEGRATION_TOKEN,
                orgId = fixture.acme.id,
                projectId = fixture.acmeApi.projectId,
            ),
        )
        val fingerprint = ClaudeSubscription.fingerprintOf("sk-ant-oat01-acme")
        val pause = pauses.record(web, fingerprint, "Credit balance is too low", task.id)
        // The seeded retry minutes: the pause ends by itself, and its sentence says when.
        val paused = ClaudeCreditPauses.sentence("Web", requireNotNull(pause.resumeAt))
        assertThat(paused).startsWith("Claude's usage limit was reached — Web's queue is paused; it resumes by itself at ")
        val id = task.id!!

        call("POST", "/api/delivery/$id/start-phase").let {
            assertThat(it.statusCode()).isEqualTo(409)
            assertThat(it.json().path("message").asText()).isEqualTo(paused)
        }
        TenantContext.run(web) {
            val queued = tasks.findById(id).orElseThrow()
            assertThat(queued.startRequestedAt).isNull()
            queued.queued = true
            queued.queuedAt = Instant.now()
            tasks.save(queued)
            deliveryQueueService.processQueue()
        }
        TenantContext.run(web) { tasks.findById(id).orElseThrow() }.let {
            assertThat(it.queued).isTrue()
            assertThat(it.queueStartFailures).isZero()
            assertThat(it.phaseStatus).isEqualTo(PhaseStatus.PENDING)
            // The pause is said in its log, as in the seed organization.
            assertThat(tasks.logOf(id).orEmpty()).contains("Queued, not started: $paused")
        }
        assertThat(TenantContext.run(fixture.acmeApi) { localSessionPolicy.refusal(claude = true) }).isNull()

        assertThat(pauses.resume(fixture.acme.id!!, fingerprint, null)).isTrue()
        assertThat(TenantContext.run(web) { deliveryService.localStartRefusal(tasks.findById(id).orElseThrow()) }).isNull()
    }

    /**
     * Auto-resume: once a pause's moment to end by itself has passed — its limit reset — it no longer holds the queue: the
     * queue's question has no answer again with no manager's resume, and the pause is marked ended by itself.
     */
    @Test
    fun `a Claude subscription pause past its moment no longer holds the queue`() {
        organizations.save(fixture.acme.apply { localSessions = true })
        orgRow(IntegrationKeys.CLAUDE_CODE_OAUTH_TOKEN, "sk-ant-oat01-acme")
        val pause = pauses.record(web, ClaudeSubscription.fingerprintOf("sk-ant-oat01-acme"), "Credit balance is too low", task.id)
        val why = { TenantContext.run(web) { deliveryService.localStartRefusal(tasks.findById(task.id!!).orElseThrow()) } }
        assertThat(why()).isEqualTo(ClaudeCreditPauses.sentence("Web", requireNotNull(pause.resumeAt)))

        jdbc.update("UPDATE claude_credit_pauses SET resume_at = now() - interval '1 minute' WHERE id = ?", pause.id)

        assertThat(why()).isNull()
        val ended = jdbc.queryForMap("SELECT resumed_at = resume_at AS by_itself, resumed_by FROM claude_credit_pauses WHERE id = ?", pause.id)
        assertThat(ended["by_itself"]).isEqualTo(true)
        assertThat(ended["resumed_by"]).isNull()
    }

    @Test
    fun `QA is refused everywhere in an organization without it, and offered nowhere`() {
        val id = task.id!!
        val refused = "QA is not available for this organization"
        TenantContext.run(web) {
            agents.save(
                DeliveryAgent(name = "gates-qa-bot", ownerEmail = boss, phases = "TESTING", tokenHash = AgentRegistryService.sha256(agentToken)),
            )
        }

        assertThat(
            call("GET", "/api/org")
                .json()
                .path("capabilities")
                .path("qa")
                .asBoolean(true),
        ).isFalse()
        val asked =
            listOf(
                call("POST", "/api/delivery/$id/qa/start", """{"mode":"MANUAL"}"""),
                call("GET", "/api/delivery/$id/qa/status"),
                call("POST", "/api/delivery/$id/qa-rework", "{}"),
                call("POST", "/api/delivery/$id/bugs/GATE-2/retry"),
                call("POST", "/api/delivery/$id/bugs/GATE-2/rework", "{}"),
                call("POST", "/api/delivery/$id/bugs/GATE-2/request-changes", """{"comment":"again"}"""),
                call("POST", "/api/delivery/$id/bugs/GATE-2/full-rework", "{}"),
                call("POST", "/api/delivery/$id/bugfixes/refresh"),
                call("GET", "/api/delivery/$id/handover/form"),
                call("POST", "/api/delivery/$id/handover/by-hand", """{"qaNotes":"n"}"""),
                call("POST", "/api/delivery/agents", """{"name":"qa-bot","ownerEmail":"$boss","phases":["TESTING"]}"""),
                call("PUT", "/api/settings/entries/${DeliverySettingKeys.QA_HANDOVER_ENABLED}?level=PROJECT", """{"value":"false"}"""),
                agentCall("/api/agent/qa/available"),
                agentCall("/api/agent/qa/$id/log", """{"phase":"TESTING","seq":1,"chunk":"hi\n"}"""),
                agentCall("/api/agent/qa/$id/heartbeat", """{"phase":"TESTING","note":"testing"}"""),
                agentCall("/api/agent/qa/$id/phase/TESTING/approve", """{"approvedBy":"$boss"}"""),
            )
        asked.forEach { assertThat(it.statusCode() to message(it)).describedAs(it.uri().path).isEqualTo(409 to refused) }

        val view = call("GET", "/api/settings/view?page=PROJECT").json()
        assertThat(view.path("entries").map { it.path("feature").asText() }).doesNotContain("QA")
        assertThat(call("GET", "/api/delivery/agents/permissions").json().path("allowedPhases").map { it.asText() })
            .doesNotContain("PREPARATION", "TESTING", "TEST_RESULT")
    }

    @Test
    fun `every task of an organization without QA is dev-tested - no QA phase, and no hand-over on its way out of REVIEW`() {
        projectRow(DeliverySettingKeys.QA_HANDOVER_ENABLED, "true")
        projectRow(DeliverySettingKeys.QA_HANDOVER_NOTES_FIELD, "customfield_10000")
        val inReview =
            TenantContext.run(web) {
                tasks.save(
                    tasks.findById(task.id!!).orElseThrow().apply {
                        phase = DeliveryPhase.REVIEW
                        phaseStatus = PhaseStatus.WAITING_APPROVAL
                    },
                )
            }

        asBoss {
            assertThat(phasesResolver.phasesFor("Story", listOf("dev.testing")).filter { it.isQaPhase }).isEmpty()
            assertThat(phasesResolver.phasesFor("Bug").filter { it.isQaPhase }).isEmpty()
            assertThat(jiraHandoverService.isOn()).describedAs("switched on in Settings, but Acme has no QA").isFalse()
            assertThat(jiraHandoverService.appliesTo(inReview)).isFalse()
            assertThat(inReview.phaseAfter()).isEqualTo(DeliveryPhase.DONE)
        }
        assertThat(call("PUT", "/api/delivery/${inReview.id}/phases", """{"phases":["IMPLEMENT","REVIEW","TESTING"]}""").statusCode())
            .isEqualTo(200)
        assertThat(TenantContext.run(web) { tasks.findById(inReview.id!!).orElseThrow().phasesList() })
            .containsExactly(DeliveryPhase.IMPLEMENT, DeliveryPhase.REVIEW)

        // The same switches with QA on: the hand-over runs and the label decides, as in the seed organization.
        organizations.save(fixture.acme.apply { qaEnabled = true })
        asBoss {
            assertThat(jiraHandoverService.isOn()).isTrue()
            assertThat(phasesResolver.phasesFor("Bug").filter { it.isQaPhase }).isNotEmpty()
        }
    }

    @Test
    fun `a project's own Claude token signs in its runs, its sibling the organization's, each in its own config dir`() {
        orgRow(IntegrationKeys.CLAUDE_CODE_OAUTH_TOKEN, "sk-ant-oat01-acme")
        projectRow(IntegrationKeys.CLAUDE_CODE_OAUTH_TOKEN, "sk-ant-oat01-web", SettingsCategory.INTEGRATION_TOKEN)

        val ofWeb = TenantContext.run(web) { mutableMapOf<String, String>().also(claudeEnvironment::apply) }
        val ofApi = TenantContext.run(fixture.acmeApi) { mutableMapOf<String, String>().also(claudeEnvironment::apply) }

        assertThat(ofWeb["CLAUDE_CODE_OAUTH_TOKEN"]).isEqualTo("sk-ant-oat01-web")
        assertThat(ofApi["CLAUDE_CODE_OAUTH_TOKEN"]).isEqualTo("sk-ant-oat01-acme")
        assertThat(ofWeb["CLAUDE_CONFIG_DIR"]).isEqualTo(File(repos, ".projects/${web.storageKey}/.claude-cli").path)
        assertThat(ofApi["CLAUDE_CONFIG_DIR"]).isEqualTo(File(repos, ".projects/${fixture.acmeApi.storageKey}/.claude-cli").path)
        val webConfig = File(ofWeb.getValue("CLAUDE_CONFIG_DIR"))
        assertThat(webConfig).isDirectory()
        // The test profile's server config dir is an empty fixture: nothing of a real ~/.claude is copied or linked in. The
        // project's own skills/ is made by each run as it opens, not here.
        assertThat(webConfig.list()).isEmpty()
        // The seed project's runs get a config dir of their own too. Its token is the seed organization's row.
        val ofSeed =
            SeedOrgClaude.subscribed(settingsRows) {
                TenantContext.run(TestTenancy.SEED) { mutableMapOf<String, String>().also(claudeEnvironment::apply) }
            }
        assertThat(ofSeed["CLAUDE_CONFIG_DIR"]).isEqualTo(File(repos, ".projects/${TestTenancy.SEED.storageKey}/.claude-cli").path)
        assertThat(ofSeed).containsKey("CLAUDE_CODE_OAUTH_TOKEN")
    }

    /**
     * Claude API key: Acme's Defaults for projects name the API key for Claude. Without a key the gate refuses
     * web's Claude runs with its sentence, though Acme has a subscription; with one, web's session — a fake CLI that writes
     * down the environment it got — runs with ANTHROPIC_API_KEY and no token, and the project's banner says the method.
     * The seed organization names no method: the seed project's runs keep its token, and get no key even when it has one.
     */
    @Test
    fun `an organization on its API key runs Claude by the key alone, and the seed organization keeps its token`() {
        organizations.save(fixture.acme.apply { localSessions = true })
        orgRow(IntegrationKeys.CLAUDE_CODE_OAUTH_TOKEN, "sk-ant-oat01-acme")
        settingsRows
            .findAllByKey(DeliverySettingKeys.ENGINE_AUTH)
            .filter {
                it.orgId == fixture.acme.id && it.projectId == null
            }.forEach(settingsRows::delete)
        settingsRows.save(
            SettingsEntry(
                DeliverySettingKeys.ENGINE_AUTH,
                """{"anthropic":{"method":"apikey"},"openai":{"method":"apikey"}}""",
                SettingsCategory.DELIVERY_SETTING,
                orgId = fixture.acme.id,
            ),
        )
        resolver.evict()
        assertThat(TenantContext.run(web) { localSessionPolicy.refusal(claude = true) }).isEqualTo(ClaudeCredentials.API_KEY_REQUIRED)
        call("GET", "/api/delivery/config").json().path("claudeSubscription").let {
            assertThat(it.path("missing").asBoolean()).isTrue()
            assertThat(it.path("anotherEngineConnected").asBoolean(true)).describedAs("no engine at all: the banner speaks").isFalse()
        }
        // Gemini connected instead: the project's work has an engine to run on, and the banner has nothing to say.
        val geminiKey = orgRow(IntegrationKeys.GEMINI_API_KEY, "a-gemini-key")
        call("GET", "/api/delivery/config").json().path("claudeSubscription").let {
            assertThat(it.path("missing").asBoolean()).describedAs("Claude's credential is still not set").isTrue()
            assertThat(it.path("anotherEngineConnected").asBoolean()).isTrue()
        }
        settingsRows.delete(geminiKey)
        resolver.evict()

        orgRow(IntegrationKeys.ANTHROPIC_API_KEY, "sk-ant-api03-acme")
        assertThat(TenantContext.run(web) { localSessionPolicy.refusal(claude = true) }).isNull()
        call("GET", "/api/delivery/config").json().path("claudeSubscription").let {
            assertThat(it.path("missing").asBoolean()).isFalse()
            assertThat(it.path("anotherEngineConnected").asBoolean(true)).isFalse()
            assertThat(it.path("method").asText()).isEqualTo("API_KEY")
        }

        val written = File(repos, "claude-environment.txt")
        val cli =
            File(repos, "fake-claude").apply {
                writeText("#!/bin/sh\nenv > '${written.absolutePath}'\n")
                setExecutable(true)
            }
        val binary = jdbc.queryForObject("SELECT value FROM settings WHERE key = ? AND org_id IS NULL", String::class.java, CLAUDE_BINARY)
        jdbc.update("UPDATE settings SET value = ? WHERE key = ? AND org_id IS NULL", cli.absolutePath, CLAUDE_BINARY)
        resolver.evict()
        val log = StringBuilder()
        val ended = CountDownLatch(1)
        try {
            val started = TenantContext.run(web) { sessions.startSessionWithSink(sink(log) { ended.countDown() }, "p", "IMPLEMENT") }
            assertThat(started).describedAs(log.toString()).isTrue()
            assertThat(ended.await(60, TimeUnit.SECONDS)).describedAs(log.toString()).isTrue()
        } finally {
            jdbc.update("UPDATE settings SET value = ? WHERE key = ? AND org_id IS NULL", binary, CLAUDE_BINARY)
            resolver.evict()
        }
        val environment = written.readLines().filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
        assertThat(environment["ANTHROPIC_API_KEY"]).isEqualTo("sk-ant-api03-acme")
        assertThat(environment).doesNotContainKey("CLAUDE_CODE_OAUTH_TOKEN")

        val seedKey =
            settingsRows.save(
                SettingsEntry(
                    IntegrationKeys.ANTHROPIC_API_KEY,
                    "sk-ant-api03-seed-org",
                    SettingsCategory.INTEGRATION_TOKEN,
                    orgId = SeedTenancy.ORG_ID,
                ),
            )
        try {
            val ofSeed =
                SeedOrgClaude.subscribed(settingsRows) {
                    TenantContext.run(TestTenancy.SEED) { mutableMapOf<String, String>().also(claudeEnvironment::apply) }
                }
            assertThat(ofSeed).containsKey("CLAUDE_CODE_OAUTH_TOKEN").doesNotContainKey("ANTHROPIC_API_KEY")
        } finally {
            settingsRows.delete(seedKey)
        }
    }

    /**
     * Acme is not allowed Codex by subscription. A save of engine-auth that names it — for web or as
     * Acme's default — is refused with the sentence; one the database holds from before refuses web's Codex start (409) and
     * holds its queue; once a platform admin allows Acme, the save is taken and the start is not refused for it.
     */
    @Test
    fun `Codex by subscription in an organization the platform does not allow is refused at its save and at its start`() {
        organizations.save(fixture.acme.apply { localSessions = true })
        projectRow(DeliverySettingKeys.MODELS_BY_PHASE, """{"IMPLEMENT":{"provider":"openai","model":"gpt-5.5"}}""")
        val subscription = """{"value":"{\"openai\":{\"method\":\"subscription\"}}"}"""
        val refused = "Codex by subscription runs only in organizations the platform allows — use an OpenAI API key"

        listOf("PROJECT", "ORG").forEach { level ->
            call("PUT", "/api/settings/entries/delivery.engine-auth?level=$level", subscription).let {
                assertThat(it.statusCode()).describedAs(level).isEqualTo(400)
                assertThat(message(it)).describedAs(level).startsWith(refused)
            }
        }
        assertThat(
            call(
                "PUT",
                "/api/settings/entries/delivery.engine-auth?level=PROJECT",
                """{"value":"{\"openai\":{\"method\":\"apiKey\"}}"}""",
            ).statusCode(),
        ).isEqualTo(200)
        assertThat(
            call("GET", "/api/delivery/engines")
                .json()
                .single { it.path("id").asText() == EngineId.CODEX.id }
                .path("subscriptionAllowed")
                .asBoolean(),
        ).isFalse()

        // A row written before the rule: the start says why, and the queue holds the task.
        settingsRows.findAllByKey(DeliverySettingKeys.ENGINE_AUTH).filter { it.projectId == web.projectId }.forEach(settingsRows::delete)
        projectRow(DeliverySettingKeys.ENGINE_AUTH, """{"openai":{"method":"subscription"}}""")
        call("POST", "/api/delivery/${task.id}/start-phase").let {
            assertThat(it.statusCode()).isEqualTo(409)
            assertThat(message(it)).startsWith(refused)
        }
        assertThat(TenantContext.run(web) { deliveryService.localStartRefusal(tasks.findById(task.id!!).orElseThrow()) }).startsWith(refused)

        organizations.save(fixture.acme.apply { engineSubscriptions = true })
        assertThat(TenantContext.run(web) { deliveryService.localStartRefusal(tasks.findById(task.id!!).orElseThrow()) }).isNull()
        assertThat(TenantContext.run(web) { sessions.launchRefusal(task.id!!, "IMPLEMENT") }).isNull()
        assertThat(call("PUT", "/api/settings/entries/delivery.engine-auth?level=PROJECT", subscription).statusCode()).isEqualTo(200)
    }

    private fun held() = mutableSetOf(requireNotNull(roles.findByName(Roles.USER)))

    /** A call of Bea's as the UI makes it in web: her token, web named. */
    private fun call(
        method: String,
        path: String,
        body: String? = null,
    ): HttpResponse<String> =
        http.send(
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Authorization", "Bearer ${tokens.accessTokenOf(boss, users)}")
                .header("X-Cruise-Project", web.projectId.toString())
                .header("Content-Type", "application/json")
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    /** A call of the QA agent registered in web, with its token: a GET, or a POST of [body] when there is one. */
    private fun agentCall(
        path: String,
        body: String? = null,
    ): HttpResponse<String> =
        http.send(
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Authorization", "Bearer $agentToken")
                .header("Content-Type", "application/json")
                .let { if (body == null) it.GET() else it.POST(HttpRequest.BodyPublishers.ofString(body)) }
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    private fun HttpResponse<String>.json(): JsonNode = json.readTree(body())

    /** The refusal's sentence, where every page reads it: the body's `message`. */
    private fun message(response: HttpResponse<String>): String = response.json().path("message").asText()

    /** [block] as Bea's request runs it in web. */
    private fun <T> asBoss(block: () -> T): T {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken(boss, null, listOf(SimpleGrantedAuthority("ROLE_${Roles.MANAGER}")))
        return TenantContext.run(web, block)
    }

    private fun orgRow(
        key: String,
        value: String,
    ) = settingsRows.save(SettingsEntry(key, value, SettingsCategory.INTEGRATION_TOKEN, orgId = fixture.acme.id)).also { resolver.evict() }

    private fun projectRow(
        key: String,
        value: String,
        category: SettingsCategory = SettingsCategory.DELIVERY_SETTING,
    ) = settingsRows.save(SettingsEntry(key, value, category, orgId = web.orgId, projectId = web.projectId)).also { resolver.evict() }

    /** A sink that keeps what a launch said, and tells [ended] when its session ends. */
    private fun sink(
        log: StringBuilder,
        ended: (Boolean) -> Unit = {},
    ) = object : SessionSink {
        override val key: UUID = UUID.randomUUID()
        override val workingDir: String? = null
        override val wsChannelId: String? = null

        override fun onStart() {}

        override fun onStartFailure() {}

        override fun appendLog(text: String) {
            log.append(text)
        }

        override fun onFinish(success: Boolean) = ended(success)
    }

    private companion object {
        const val REPOS_BASE = DeliverySettingKeys.REPOS_BASE_PATH
        const val CLAUDE_BINARY = DeliverySettingKeys.CLAUDE_BINARY
    }
}
