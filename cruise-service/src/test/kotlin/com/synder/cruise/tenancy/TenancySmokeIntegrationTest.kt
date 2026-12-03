package com.synder.cruise.tenancy

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.jobs.PhaseWatchdogJob
import com.synder.cruise.delivery.config.jobs.QueueJob
import com.synder.cruise.delivery.config.jobs.RepoRefreshJob
import com.synder.cruise.delivery.config.jobs.ReviewMonitorJob
import com.synder.cruise.delivery.config.jobs.SourceSyncJob
import com.synder.cruise.delivery.domain.DeliveryAgent
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.external.service.AgentRegistryService
import com.synder.cruise.delivery.external.service.EXTERNAL_WORKER_ID
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.delivery.service.NewTaskTarget
import com.synder.cruise.delivery.slack.SlackModalBuilder
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.jira.JiraIssue
import com.synder.cruise.integration.slack.SlackClient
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
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.time.Instant
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyMap
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.timeout
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.quartz.JobExecutionContext
import org.slf4j.Logger.ROOT_LOGGER_NAME
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationContextInitializer
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.core.env.Environment
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.ContextConfiguration
import org.springframework.test.context.bean.override.mockito.MockitoBean

/**
 * The portal as production runs it, every piece of work naming its tenant: two organizations with a project
 * each, the five Quartz jobs run once by hand (Quartz is off here), the startup passes, an agent's poll and claim through
 * its token, a signed Slack command and submission per organization — each task landing in its own organization's Slack
 * project — a password sign-in with `/me`, and an invitation accepted. All of it runs without one line of the four
 * reports that name a path with no tenant: the log the owner greps stays empty.
 *
 * Jira, GitHub and Slack are stubbed; a captured-log appender on the root logger holds what was reported meanwhile — and
 * one attached before the context starts ([StartupLog]) what its startup reported, the startup passes on
 * `ApplicationReadyEvent` included. The stubs make a context no other class shares, so it is closed after this one
 * ([DirtiesContext]) rather than kept in the test JVM's context cache, whose memory the rest of the suite needs.
 */
@DirtiesContext
@ContextConfiguration(initializers = [TenancySmokeIntegrationTest.StartupLog::class])
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class TenancySmokeIntegrationTest {
    @MockitoBean lateinit var jiraClient: JiraClient

    @MockitoBean lateinit var gitHubClient: GitHubClient

    @MockitoBean lateinit var slackClient: SlackClient

    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var passwords: PasswordEncoder

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var settingsRows: SettingsRepository

    @Autowired lateinit var resolver: DeliverySettingsResolver

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var agents: DeliveryAgentRepository

    @Autowired lateinit var executions: PhaseExecutionRepository

    @Autowired lateinit var startup: TenantStartup

    @Autowired lateinit var queueJob: QueueJob

    @Autowired lateinit var sourceSyncJob: SourceSyncJob

    @Autowired lateinit var reviewMonitorJob: ReviewMonitorJob

    @Autowired lateinit var reviewMonitorPasses: OrganizationPasses

    @Autowired lateinit var phaseWatchdogJob: PhaseWatchdogJob

    @Autowired lateinit var repoRefreshJob: RepoRefreshJob

    @Autowired lateinit var dataSource: DataSource

    private val ann = "smoke-ann@acme.example"
    private val dev = "smoke-dev@acme.example"
    private val bo = "smoke-bo@acme.example"
    private val newcomer = "smoke-new@acme.example"
    private val cleo = "smoke-cleo@acme.example"
    private val people = listOf(ann, dev, bo, newcomer, cleo)
    private val agentToken = AgentRegistryService.generateToken()

    private lateinit var alpha: Organization
    private lateinit var beta: Organization
    private lateinit var alphaWeb: Tenant
    private lateinit var betaApp: Tenant

    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    private val captured = ListAppender<ILoggingEvent>()
    private val root get() = LoggerFactory.getLogger(ROOT_LOGGER_NAME) as Logger

    @BeforeEach
    fun setUp() {
        // The context has started by now: what it reported meanwhile is held, and nothing more is added.
        root.detachAppender(startupLog)
        alpha = organizations.save(Organization(slug = "smoke-alpha", name = "Alpha", status = OrganizationStatus.ACTIVE))
        beta = organizations.save(Organization(slug = "smoke-beta", name = "Beta", status = OrganizationStatus.ACTIVE))
        alphaWeb = tenantOf(projects.save(Project(orgId = alpha.id!!, key = "web", name = "Alpha Web", storageKey = "smoke-alpha-web")))
        betaApp = tenantOf(projects.save(Project(orgId = beta.id!!, key = "app", name = "Beta App", storageKey = "smoke-beta-app")))

        val join = TenancyMembers(members, projectMembers, roles)
        val annAccount =
            User(email = ann, authProvider = AuthProvider.LOCAL, password = passwords.encode("the right password"), emailVerifiedAt = Instant.now())
        join.join(account(annAccount), alpha.id!!, manager = true)
        join.join(
            account(User(email = dev, authProvider = AuthProvider.GOOGLE)),
            alpha.id!!,
            projects =
                mapOf(alphaWeb.projectId!! to setOf(Roles.DEVELOPER)),
        )
        join.join(account(User(email = bo, authProvider = AuthProvider.GOOGLE)), beta.id!!, manager = true)
        account(User(email = newcomer, authProvider = AuthProvider.GOOGLE, emailVerifiedAt = Instant.now()))

        // Each organization's own Slack app, and the Jira project each project's tasks go to: a Jira issue first.
        orgSetting(alpha, IntegrationKeys.SLACK_SIGNING_SECRET, "alpha-signing-secret", SettingsCategory.INTEGRATION_TOKEN)
        orgSetting(beta, IntegrationKeys.SLACK_SIGNING_SECRET, "beta-signing-secret", SettingsCategory.INTEGRATION_TOKEN)
        orgSetting(alpha, DeliverySettingKeys.GITHUB_ORG, "smoke-alpha", SettingsCategory.DELIVERY_SETTING)
        projectSetting(alphaWeb, DeliverySettingKeys.JIRA_PROJECT_KEY, "SMA")
        projectSetting(betaApp, DeliverySettingKeys.JIRA_PROJECT_KEY, "SMB")
        projectSetting(alphaWeb, DeliverySettingKeys.NEW_TASK_TARGET, NewTaskTarget.JIRA_AND_CRUISE)
        projectSetting(betaApp, DeliverySettingKeys.NEW_TASK_TARGET, NewTaskTarget.JIRA_AND_CRUISE)
        // The branch an agent is told to start from: a project names it, nothing stands in for it.
        projectSetting(alphaWeb, DeliverySettingKeys.BASE_BRANCH, "main")
        resolver.evict()

        TenantContext.run(alphaWeb) {
            agents.save(
                DeliveryAgent(name = "smoke-alpha-bot", ownerEmail = dev, phases = "IMPLEMENT", tokenHash = AgentRegistryService.sha256(agentToken)),
            )
        }
        stubIntegrations()

        captured.start()
        root.addAppender(captured)
    }

    @AfterEach
    fun tearDown() {
        root.detachAppender(captured)
        captured.stop()
        jdbc.update("DELETE FROM audit_logs WHERE org_id IN (?, ?)", alpha.id, beta.id)
        jdbc.update("DELETE FROM settings WHERE org_id IN (?, ?)", alpha.id, beta.id)
        jdbc.update(
            "DELETE FROM settings WHERE org_id = ? AND project_id IS NULL AND key = ? AND value = ?",
            SeedTenancy.ORG_ID,
            IntegrationKeys.SLACK_SIGNING_SECRET,
            SEED_ORG_SECRET,
        )
        people.forEach { users.findByEmail(it)?.let(users::delete) }
        organizations.deleteById(alpha.id!!)
        organizations.deleteById(beta.id!!)
        resolver.evict()
    }

    @Test
    fun `the portal's every way in and every background pass names its tenant`() {
        val run = waitingRun(alphaWeb, "SMA-7")

        // Background: the startup passes and one pass of each Quartz job, as their triggers would run them.
        startup.cleanWorkspaces()
        startup.failCutOffChatTurns()
        startup.abandonOrphanedRuns()
        startup.reconcileTasks()
        startup.reconcileBugFixes()
        startup.recoverSources()
        val context = mock(JobExecutionContext::class.java)
        queueJob.execute(context)
        sourceSyncJob.execute(context)
        reviewMonitorJob.execute(context)
        // The review monitor hands each organization's pass to a thread of its own: the round is over once they have ended.
        assertThat(reviewMonitorPasses.awaitIdle(Duration.ofSeconds(30))).isTrue()
        phaseWatchdogJob.execute(context)
        repoRefreshJob.execute(context)

        // An external agent's poll and claim, through its token.
        val available = agentCall("GET", "/api/agent/implement/available")
        assertThat(available.statusCode()).describedAs(available.body()).isEqualTo(200)
        assertThat(available.json().map { it.path("executionId").asText() }).contains(run.toString())
        val claimed = agentCall("POST", "/api/agent/executions/$run/claim")
        assertThat(claimed.statusCode()).describedAs(claimed.body()).isEqualTo(200)

        // Slack, per organization: the command opens the modal, the submission makes the task in its own project.
        slackTask("/api/slack/${alpha.slug}", "alpha-signing-secret", "UA", "SMA-1", alphaWeb.projectId!!)
        slackTask("/api/slack/${beta.slug}", "beta-signing-secret", "UB", "SMB-1", betaApp.projectId!!)

        // A password sign-in and who the person is.
        val login = call(null, "POST", "/api/auth/login", """{"email":"$ann","password":"the right password"}""")
        assertThat(login.statusCode()).describedAs(login.body()).isEqualTo(200)
        val me = callWith(login.json().path("accessToken").asText(), "GET", "/api/auth/me")
        assertThat(me.statusCode()).isEqualTo(200)
        assertThat(
            me
                .json()
                .path("organization")
                .path("id")
                .asText(),
        ).isEqualTo(alpha.id.toString())

        // An invitation sent and accepted.
        val invited =
            call(
                ann,
                "POST",
                "/api/org/invitations",
                """{"email":"$newcomer","orgRole":"MEMBER","projects":[{"projectId":"${alphaWeb.projectId}","roles":["DEVELOPER"]}]}""",
            )
        assertThat(invited.statusCode()).describedAs(invited.body()).isEqualTo(201)
        val token =
            invited
                .json()
                .path("link")
                .asText()
                .substringAfter("#token=")
        val accepted = call(newcomer, "POST", "/api/invitations/accept", """{"token":"$token"}""")
        assertThat(accepted.statusCode()).describedAs(accepted.body()).isEqualTo(200)
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(users.findByEmail(newcomer)!!.id!!).singleOrNull()?.orgId).isEqualTo(alpha.id)

        assertThat(reports()).describedAs("the reports of a path with no tenant").isEmpty()

        // The context's own startup too: the startup passes ran as it started, and a pass that reports once per caller
        // would not say it again when called above.
        assertThat(startupLog.list.map { it.formattedMessage }).describedAs("the startup was captured").anyMatch { it.startsWith("Started ") }
        assertThat(reportsIn(startupLog.list)).describedAs("the reports while the context started").isEmpty()

        // The capture itself works: a project's setting read with no tenant here is reported, and caught.
        TenantContext.run(null) { resolver.getString(DeliverySettingKeys.JIRA_PROJECT_KEY, "") }
        assertThat(reports()).singleElement().asString().contains("was read with no tenant set")
    }

    /** Org B's person, through org A's Slack app (its URL, its secret), is refused by DM: nothing lands in either organization. */
    @Test
    fun `a Slack user of one organization at another's URL is refused, and no task is made`() {
        val command = "trigger_id=T-UB&text=" + URLEncoder.encode("Fix the export", StandardCharsets.UTF_8)
        assertThat(slack("/api/slack/${alpha.slug}/command", "alpha-signing-secret", command).statusCode()).isEqualTo(200)
        val submitted = slack("/api/slack/${alpha.slug}/interactive", "alpha-signing-secret", submission("UB"))
        assertThat(submitted.statusCode()).isEqualTo(200)

        verify(slackClient, timeout(20_000)).sendDm("UB", "⛔ You don't have access to Alpha Web on Cruise — ask a manager of Alpha.")
        verify(jiraClient, never()).createIssue(anyString(), anyString(), anyString(), anyString(), anyMap())
        assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM delivery_tasks WHERE project_id IN (?, ?)",
                Long::class.java,
                alphaWeb.projectId,
                betaApp.projectId,
            ),
        ).isZero()
        assertThat(reports()).describedAs("the reports of a path with no tenant").isEmpty()
    }

    /**
     * The URLs from before organizations, which named none, are gone: a request there signed with the seed organization's own Slack
     * secret, by one of its members — what R8a's alias served — opens no modal and makes no task in the seed project.
     */
    @Test
    fun `the old Slack URLs, with no organization, serve nothing - the seed organization's signed request neither`() {
        TenancyMembers(members, projectMembers, roles).join(
            account(User(email = cleo, authProvider = AuthProvider.GOOGLE)),
            SeedTenancy.ORG_ID,
            projects = mapOf(SeedTenancy.PROJECT_ID to setOf(Roles.DEVELOPER)),
        )
        settingsRows.save(
            SettingsEntry(
                key = IntegrationKeys.SLACK_SIGNING_SECRET,
                value = SEED_ORG_SECRET,
                category = SettingsCategory.INTEGRATION_TOKEN,
                orgId = SeedTenancy.ORG_ID,
            ),
        )
        resolver.evict()
        `when`(slackClient.lookupEmail("UC")).thenReturn(cleo)
        val seedTasks = {
            jdbc.queryForObject(
                "SELECT count(*) FROM delivery_tasks WHERE project_id = ?",
                Long::class.java,
                SeedTenancy.PROJECT_ID,
            )
        }
        val before = seedTasks()
        val command = "trigger_id=T-UC&text=" + URLEncoder.encode("Fix the export", StandardCharsets.UTF_8)

        assertThat(slack("/api/slack/command", SEED_ORG_SECRET, command).statusCode()).isIn(404, 405)
        assertThat(slack("/api/slack/interactive", SEED_ORG_SECRET, submission("UC")).statusCode()).isIn(404, 405)

        verify(slackClient, never()).openModal(anyString(), anyMap())
        verify(jiraClient, never()).createIssue(anyString(), anyString(), anyString(), anyString(), anyMap())
        assertThat(seedTasks()).describedAs("the seed project's tasks").isEqualTo(before)
        assertThat(reports()).describedAs("the reports of a path with no tenant").isEmpty()
    }

    private fun reports(): List<String> = reportsIn(captured.list)

    private fun reportsIn(events: List<ILoggingEvent>): List<String> =
        events
            .toList()
            .filter { it.level == Level.WARN && NO_TENANT.containsMatchIn(it.formattedMessage) }
            .map { it.formattedMessage }

    /** Attaches [startupLog] to the root logger before the context is refreshed, so its startup's reports are caught too. */
    class StartupLog : ApplicationContextInitializer<ConfigurableApplicationContext> {
        override fun initialize(context: ConfigurableApplicationContext) {
            startupLog.start()
            (LoggerFactory.getLogger(ROOT_LOGGER_NAME) as Logger).addAppender(startupLog)
        }
    }

    /**
     * A signed `/command` and `view_submission` of the Slack app at [urlBase] (`/api/slack/{orgSlug}`)
     * by Slack user [slackUser]; the task [issueKey] lands in project [projectId].
     */
    private fun slackTask(
        urlBase: String,
        secret: String,
        slackUser: String,
        issueKey: String,
        projectId: UUID,
    ) {
        val command = "trigger_id=T-$slackUser&text=" + URLEncoder.encode("Fix the export", StandardCharsets.UTF_8)
        assertThat(slack("$urlBase/command", secret, command).statusCode()).isEqualTo(200)

        val submitted = slack("$urlBase/interactive", secret, submission(slackUser))
        assertThat(submitted.statusCode()).isEqualTo(200)

        await().atMost(Duration.ofSeconds(20)).untilAsserted {
            val landed = jdbc.queryForList("SELECT project_id FROM delivery_tasks WHERE issue_key = ?", UUID::class.java, issueKey)
            assertThat(landed).describedAs("%s's project", issueKey).containsExactly(projectId)
        }
    }

    /** The form body of Slack user [slackUser]'s `view_submission` of the create-a-task modal. */
    private fun submission(slackUser: String): String {
        val payload =
            """
            {"type":"view_submission","user":{"id":"$slackUser"},"view":{"callback_id":"${SlackModalBuilder.CALLBACK_ID}","state":{"values":{
              "${SlackModalBuilder.BLOCK_TITLE}":{"${SlackModalBuilder.ACTION_TITLE}":{"value":"Fix the export"}},
              "${SlackModalBuilder.BLOCK_DESCRIPTION}":{"${SlackModalBuilder.ACTION_DESCRIPTION}":{"value":"It crashes"}}
            }}}}
            """.trimIndent()
        return "payload=" + URLEncoder.encode(payload, StandardCharsets.UTF_8)
    }

    private fun stubIntegrations() {
        `when`(slackClient.lookupEmail("UA")).thenReturn(ann)
        `when`(slackClient.lookupEmail("UB")).thenReturn(bo)
        `when`(slackClient.sendDm(anyString(), anyString())).thenReturn("1.0")
        `when`(jiraClient.browseBaseUrl()).thenReturn("https://jira.example/browse")
        // The Jira project the issue was made in names it: SMA-1 in Alpha's, SMB-1 in Beta's.
        `when`(jiraClient.createIssue(anyString(), anyString(), anyString(), anyString(), anyMap())).thenAnswer {
            "${it.arguments[0] as String}-1"
        }
        listOf("SMA-1", "SMB-1").forEach { `when`(jiraClient.getIssue(it)).thenReturn(issue(it)) }
    }

    private fun issue(key: String) =
        JiraIssue(
            key = key,
            summary = "Fix the export",
            status = "To Do",
            issueType = "Task",
            assignee = null,
            qaUsers = emptyList(),
            score = null,
            flagged = false,
            flagComment = null,
            parentKey = null,
            fixVersions = emptyList(),
            migrationConfigChanges = null,
            subtasks = emptyList(),
            timeSpentSeconds = null,
            aggregateTimeSpentSeconds = null,
            affectedProducts = emptyList(),
            affectedProjects = emptyList(),
            customFields = emptyMap(),
        )

    /** A task of [tenant]'s in IMPLEMENT and its run waiting for an external agent; answers the run's id. */
    private fun waitingRun(
        tenant: Tenant,
        key: String,
    ): UUID =
        TenantContext.run(tenant) {
            val task =
                tasks.save(
                    DeliveryTask(issueKey = key, summary = "An agent's task", phase = DeliveryPhase.IMPLEMENT, phaseStatus = PhaseStatus.RUNNING),
                )
            executions
                .save(
                    PhaseExecution(
                        taskId = task.id,
                        kind = ExecutionKind.PHASE,
                        issueKey = key,
                        phaseKey = DeliveryPhase.IMPLEMENT.name,
                        workerId = EXTERNAL_WORKER_ID,
                        state = ExecutionState.PENDING,
                    ),
                ).id!!
        }

    private fun account(user: User): User {
        user.roles.add(requireNotNull(roles.findByName(Roles.USER)))
        return users.save(user)
    }

    private fun tenantOf(project: Project) = Tenant(project.orgId, project.id, project.storageKey)

    private fun orgSetting(
        org: Organization,
        key: String,
        value: String,
        category: SettingsCategory,
    ) = settingsRows.save(SettingsEntry(key = key, value = value, category = category, orgId = org.id))

    private fun projectSetting(
        tenant: Tenant,
        key: String,
        value: String,
    ) = settingsRows.save(
        SettingsEntry(key = key, value = value, category = SettingsCategory.DELIVERY_SETTING, orgId = tenant.orgId, projectId = tenant.projectId),
    )

    private fun slack(
        path: String,
        secret: String,
        body: String,
    ): HttpResponse<String> {
        val ts = (System.currentTimeMillis() / 1000).toString()
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(secret.toByteArray(), "HmacSHA256")) }
        val signature = "v0=" + mac.doFinal("v0:$ts:$body".toByteArray()).joinToString("") { "%02x".format(it) }
        val request =
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("X-Slack-Request-Timestamp", ts)
                .header("X-Slack-Signature", signature)
                .POST(HttpRequest.BodyPublishers.ofString(body))
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun agentCall(
        method: String,
        path: String,
    ): HttpResponse<String> = callWith(agentToken, method, path)

    private fun call(
        email: String?,
        method: String,
        path: String,
        body: String? = null,
    ): HttpResponse<String> = callWith(email?.let { tokens.accessTokenOf(it, users) }, method, path, body)

    private fun callWith(
        bearer: String?,
        method: String,
        path: String,
        body: String? = null,
    ): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Content-Type", "application/json")
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        bearer?.let { request.header("Authorization", "Bearer $it") }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.json(): JsonNode = json.readTree(body().ifEmpty { "{}" })

    companion object {
        /** What the context logged while it started ([StartupLog]); no more is added once the first test begins. */
        private val startupLog = ListAppender<ILoggingEvent>()

        /** The four reports of a path with no tenant, as the owner's grep matches them. */
        private val NO_TENANT =
            Regex("No tenant set for a|was read with no tenant set|Tenant changed inside an open transaction|in a session opened with")

        /** The seed organization's Slack signing secret, for the old URLs' test only (its row is deleted after it). */
        private const val SEED_ORG_SECRET = "smoke-seed-org-signing-secret"
    }
}
