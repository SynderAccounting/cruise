package com.synder.cruise.delivery.controller

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.Chat
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.domain.TaskSource
import com.synder.cruise.delivery.domain.TaskTracker
import com.synder.cruise.delivery.repository.ChatRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.TaskActionPermission
import com.synder.cruise.delivery.service.TaskActionRefusal
import com.synder.cruise.security.accessTokenOf
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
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
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

/**
 * Who may act in the Delivery area, over HTTP. Acme's web has a task in Plan and one in Review, both made in Cruise. Bea
 * manages Acme; Pat is web's Product Owner, Polly its Product Owner and Developer, Dev its Developer, Lee its Lead; Vic
 * reaches web with no role in it.
 *
 * The application context is WebSocketTenancyIntegrationTest's — a real port — so no new one starts.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class TaskActionPermissionIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var chats: ChatRepository

    @Autowired lateinit var resolver: DeliverySettingsResolver

    @Autowired lateinit var dataSource: DataSource

    private val bea = "act-bea@acme.example"
    private val pat = "act-pat@acme.example"
    private val polly = "act-polly@acme.example"
    private val dev = "act-dev@acme.example"
    private val lee = "act-lee@acme.example"
    private val vic = "act-vic@acme.example"
    private val people = listOf(bea, pat, polly, dev, lee, vic)

    private lateinit var fixture: TenancyFixture
    private lateinit var inPlan: UUID
    private lateinit var inReview: UUID
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val web get() = fixture.acmeWeb
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "task-actions")
        val join = TenancyMembers(members, projectMembers, roles)
        val project = web.projectId!!
        join.join(user(bea), fixture.acme.id!!, manager = true)
        join.join(user(pat), fixture.acme.id!!, projects = mapOf(project to setOf(Roles.PRODUCT_OWNER)))
        join.join(user(polly), fixture.acme.id!!, projects = mapOf(project to setOf(Roles.PRODUCT_OWNER, Roles.DEVELOPER)))
        join.join(user(dev), fixture.acme.id!!, projects = mapOf(project to setOf(Roles.DEVELOPER)))
        join.join(user(lee), fixture.acme.id!!, projects = mapOf(project to setOf(Roles.LEAD)))
        join.join(user(vic), fixture.acme.id!!, projects = mapOf(project to emptySet()))
        inPlan = task("WEB-1", DeliveryPhase.PLAN)
        inReview = task("WEB-2", DeliveryPhase.REVIEW)
    }

    @AfterEach
    fun tearDown() {
        jdbc.update("DELETE FROM audit_logs WHERE org_id = ?", fixture.acme.id)
        people.forEach { jdbc.update("DELETE FROM audit_logs WHERE username = ?", it) }
        fixture.close()
        people.forEach { email -> users.findByEmail(email)?.let(users::delete) }
        resolver.evict()
    }

    /** Every write of the Delivery area is refused before it runs, with the sentence the page shows; every read is open. */
    @Test
    fun `somebody with no project role is refused every action, and reads everything`() {
        val chat = UUID.randomUUID()
        val writes =
            listOf(
                Triple("POST", "/api/delivery/create", """{"issueKey":"ACME-1"}"""),
                Triple("POST", "/api/delivery/tasks", """{"title":"Refunds"}"""),
                Triple("POST", "/api/delivery/sync-sources", null),
                Triple("POST", "/api/delivery/repos/init", null),
                Triple("POST", "/api/delivery/repos/refresh", null),
                Triple("POST", "/api/delivery/repos/core/agents-file", null),
                Triple("POST", "/api/delivery/$inPlan/links", """{"item":"ACME-2"}"""),
                Triple("DELETE", "/api/delivery/$inPlan/links/${UUID.randomUUID()}", null),
                Triple("POST", "/api/delivery/$inPlan/duplicate-of", """{"key":"WEB-2"}"""),
                Triple("PUT", "/api/delivery/$inPlan/description", """{"description":"Changed"}"""),
                Triple("POST", "/api/delivery/$inPlan/advance", null),
                Triple("POST", "/api/delivery/$inPlan/start-phase", null),
                Triple("POST", "/api/delivery/$inPlan/continue", null),
                Triple("POST", "/api/delivery/$inPlan/stop-phase", null),
                Triple("POST", "/api/delivery/$inPlan/handover/by-hand", "{}"),
                Triple("PUT", "/api/delivery/$inPlan/phases/PLAN/expert", """{"enabled":true}"""),
                Triple("PUT", "/api/delivery/$inPlan/autopilot", """{"enabled":true}"""),
                Triple("PUT", "/api/delivery/$inPlan/owner", """{"email":"$vic"}"""),
                Triple("POST", "/api/delivery/$inPlan/request-changes", """{"comment":"Again"}"""),
                Triple("POST", "/api/delivery/$inPlan/full-rework", """{"fromPhase":"RESEARCH","comment":"Again"}"""),
                Triple("POST", "/api/delivery/$inPlan/qa-rework", "{}"),
                Triple("POST", "/api/delivery/$inPlan/refresh-pr-status", null),
                Triple("DELETE", "/api/delivery/$inPlan", null),
                Triple("POST", "/api/delivery/$inPlan/docs/PLAN/send-to-jira", null),
                Triple("PUT", "/api/delivery/$inPlan/docs/PLAN?repo=core", """{"content":"x","base":"y"}"""),
                Triple("POST", "/api/delivery/$inPlan/enqueue", null),
                Triple("PUT", "/api/delivery/$inPlan/phases", """{"phases":["PLAN"]}"""),
                Triple("PUT", "/api/delivery/$inPlan/phase-executors", """{"executors":{}}"""),
                Triple("PUT", "/api/delivery/$inPlan/repos", """{"repos":["core"]}"""),
                Triple("POST", "/api/delivery/$inPlan/bugfixes/refresh", null),
                Triple("POST", "/api/delivery/$inPlan/bugs", """{"title":"Broken"}"""),
                Triple("POST", "/api/delivery/$inPlan/bugs/WEB-9/retry", null),
                Triple("POST", "/api/delivery/$inPlan/bugs/WEB-9/rework", "{}"),
                Triple("POST", "/api/delivery/$inPlan/bugs/WEB-9/request-changes", """{"comment":"Again"}"""),
                Triple("POST", "/api/delivery/$inPlan/bugs/WEB-9/full-rework", "{}"),
                Triple("POST", "/api/delivery/$inPlan/qa/start", """{"mode":"MANUAL"}"""),
                Triple("POST", "/api/delivery/$inPlan/repos/core/merge", null),
                Triple("POST", "/api/delivery/$inPlan/merge", null),
                Triple("POST", "/api/delivery/$inPlan/close", """{"reason":"Done elsewhere"}"""),
                Triple("POST", "/api/delivery/$inPlan/merge-conflicts", """{"repo":"core"}"""),
                Triple("POST", "/api/delivery/$inPlan/settings/use-project", null),
                Triple("PUT", "/api/delivery/$inPlan/settings", "{}"),
                Triple("PUT", "/api/delivery/$inPlan/prompt-templates/IMPLEMENT", """{"body":"x"}"""),
                Triple("DELETE", "/api/delivery/$inPlan/prompt-templates/IMPLEMENT", null),
                Triple("PUT", "/api/delivery/$inPlan/sources/reading", """{"on":true}"""),
                Triple("POST", "/api/delivery/$inPlan/sources/refresh", null),
                Triple("DELETE", "/api/delivery/$inPlan/sources/1", null),
                Triple("POST", "/api/delivery/$inPlan/sources/requests", """{"kind":"jira","ref":"ACME-3"}"""),
                Triple("POST", "/api/delivery/$inPlan/chat/messages", """{"content":"Why?"}"""),
                Triple("POST", "/api/chat", """{"title":"An idea","repos":[]}"""),
                Triple("POST", "/api/chat/$chat/messages", """{"content":"Why?"}"""),
                Triple("POST", "/api/chat/$chat/approve", """{"action":"CREATE_TASK"}"""),
                Triple("POST", "/api/chat/$chat/summary", null),
                Triple("DELETE", "/api/chat/$chat", null),
            )
        for ((method, path, body) in writes) {
            val answer = call(vic, method, path, body)
            assertThat(answer.statusCode()).describedAs("$method $path: ${answer.body()}").isEqualTo(403)
            assertThat(answer.json().path("code").asText()).describedAs("$method $path").isEqualTo(TaskActionRefusal.VIEW_ONLY)
            assertThat(answer.json().path("message").asText()).isEqualTo("View only: ask the project's Lead or Project Manager for a role")
        }
        val task = TenantContext.run(web) { tasks.findById(inPlan).orElseThrow() }
        assertThat(task.description).describedAs("nothing ran").isEqualTo("Refund to the original card")
        assertThat(task.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        assertThat(TenantContext.run(web) { tasks.count() }).isEqualTo(2)

        assertThat(call(vic, "GET", "/api/delivery/config").json().path("actionRefusal").asText()).isEqualTo(TaskActionPermission.VIEW_ONLY)
        val page = call(vic, "GET", "/api/delivery/page?mine=false")
        assertThat(page.statusCode()).isEqualTo(200)
        assertThat(page.json().path("items").map { it.path("actionRefusal").asText() }).containsOnly(TaskActionPermission.VIEW_ONLY).hasSize(2)
        for (path in listOf("/api/delivery/$inPlan", "/api/delivery/$inPlan/docs", "/api/delivery/$inPlan/log", "/api/delivery/$inPlan/sources")) {
            assertThat(call(vic, "GET", path).statusCode()).describedAs(path).isEqualTo(200)
        }
    }

    /** Before Review a Product Owner acts as a Developer would; the task, the project and the list say so. */
    @Test
    fun `a Product Owner makes tasks and acts on one before Review`() {
        val made = call(pat, "POST", "/api/delivery/tasks", """{"title":"Partial refunds"}""")
        assertThat(made.statusCode()).describedAs(made.body()).isEqualTo(201)
        assertThat(made.json().path("actionRefusal").isNull).isTrue()

        val edited = call(pat, "PUT", "/api/delivery/$inPlan/description", """{"description":"Refund in part"}""")
        assertThat(edited.statusCode()).describedAs(edited.body()).isEqualTo(200)
        assertThat(edited.json().path("description").asText()).isEqualTo("Refund in part")

        assertThat(call(pat, "GET", "/api/delivery/config").json().path("actionRefusal").isNull).isTrue()
        assertThat(call(pat, "GET", "/api/delivery/$inPlan").json().path("actionRefusal").isNull).isTrue()
        assertThat(
            call(pat, "GET", "/api/delivery/$inReview").json().path("actionRefusal").asText(),
        ).isEqualTo(TaskActionPermission.BEFORE_REVIEW_ONLY)
        // Who runs it lists the registered agents for a Product Owner who owns a task; registering one stays the others'.
        assertThat(call(pat, "GET", "/api/delivery/agents").statusCode()).isEqualTo(200)
        val register = call(pat, "POST", "/api/delivery/agents", """{"name":"po-bot","ownerEmail":"$pat","phases":["IMPLEMENT"]}""")
        assertThat(register.statusCode()).describedAs(register.body()).isEqualTo(403)
    }

    /** From Review on a Product Owner holding no other role only looks — Start phase with a chat's brief included. */
    @Test
    fun `a Product Owner is refused every action on a task in Review`() {
        val taskChat =
            TenantContext.run(
                web,
            ) { chats.save(Chat(taskId = inReview, title = "WEB-2", repoTargets = "core", primaryRepo = "core")).id!! }
        val writes =
            listOf(
                Triple("POST", "/api/delivery/$inReview/advance", null),
                Triple("POST", "/api/delivery/$inReview/start-phase", null),
                Triple("POST", "/api/delivery/$inReview/stop-phase", null),
                Triple("POST", "/api/delivery/$inReview/request-changes", """{"comment":"Again"}"""),
                Triple("POST", "/api/delivery/$inReview/full-rework", """{"fromPhase":"IMPLEMENT","comment":"Again"}"""),
                Triple("POST", "/api/delivery/$inReview/merge-conflicts", """{"repo":"core"}"""),
                Triple("POST", "/api/delivery/$inReview/refresh-pr-status", null),
                Triple("PUT", "/api/delivery/$inReview/owner", """{"email":"$pat"}"""),
                Triple("PUT", "/api/delivery/$inReview/description", """{"description":"Changed"}"""),
                Triple("PUT", "/api/delivery/$inReview/repos", """{"repos":["core"]}"""),
                Triple("PUT", "/api/delivery/$inReview/autopilot", """{"enabled":true}"""),
                Triple("DELETE", "/api/delivery/$inReview", null),
                Triple("POST", "/api/delivery/$inReview/sources/refresh", null),
                Triple("POST", "/api/chat/$taskChat/approve", """{"action":"START_PHASE"}"""),
            )
        for ((method, path, body) in writes) {
            val answer = call(pat, method, path, body)
            assertThat(answer.statusCode()).describedAs("$method $path: ${answer.body()}").isEqualTo(403)
            assertThat(answer.json().path("code").asText()).describedAs("$method $path").isEqualTo(TaskActionRefusal.BEFORE_REVIEW_ONLY)
            assertThat(answer.json().path("message").asText()).isEqualTo(TaskActionPermission.BEFORE_REVIEW_ONLY)
        }
        val task = TenantContext.run(web) { tasks.findById(inReview).orElseThrow() }
        assertThat(task.description).isEqualTo("Refund to the original card")
        assertThat(task.phase).isEqualTo(DeliveryPhase.REVIEW)

        // A chat is not an action on its task: past the rule, refused for a reason of the chat's own.
        val chat = call(pat, "POST", "/api/delivery/$inReview/chat/messages", """{"content":"Why?"}""")
        assertThat(chat.statusCode()).describedAs(chat.body()).isNotEqualTo(403)
    }

    /** Close as done follows the project's matrix, not the Review rule: a Product Owner closes where the matrix lets them. */
    @Test
    fun `a Product Owner closes a task in Review where the project lets them`() {
        val refused = call(pat, "POST", "/api/delivery/$inReview/close", """{"reason":"Done elsewhere"}""")
        assertThat(refused.statusCode()).isEqualTo(403)
        assertThat(refused.json().path("code").asText()).isEqualTo(TaskActionRefusal.CLOSE_NOT_ALLOWED)

        setting(DeliverySettingKeys.CLOSE_BY_ROLE, """{"PRODUCT_OWNER": ["REVIEW"]}""")
        assertThat(call(pat, "GET", "/api/delivery/$inReview").json().path("canClose").asBoolean()).isTrue()

        val closed = call(pat, "POST", "/api/delivery/$inReview/close", """{"reason":"Done elsewhere"}""")
        assertThat(closed.statusCode()).describedAs(closed.body()).isEqualTo(200)
        assertThat(TenantContext.run(web) { tasks.findById(inReview).orElseThrow() }.phase).isEqualTo(DeliveryPhase.DONE)
    }

    /** The limit is a Product Owner's alone: another role held beside it, or any role but it, acts in Review. */
    @Test
    fun `a Product Owner who is also a Developer, and a Developer, act on a task in Review`() {
        for (who in listOf(polly, dev, bea)) {
            val edited = call(who, "PUT", "/api/delivery/$inReview/description", """{"description":"Changed by $who"}""")
            assertThat(edited.statusCode()).describedAs("$who: ${edited.body()}").isEqualTo(200)
            assertThat(edited.json().path("actionRefusal").isNull).describedAs(who).isTrue()
        }
    }

    /** A Lead gives Product Owner on the People page, as Developer and QA; the person may act from then on. */
    @Test
    fun `a Lead gives the Product Owner role, and its holder may act`() {
        val vicId = users.findByEmail(vic)!!.id
        val given = call(lee, "PATCH", "/api/project/people/$vicId", """{"access":true,"roles":["PRODUCT_OWNER"]}""")

        assertThat(given.statusCode()).describedAs(given.body()).isEqualTo(200)
        assertThat(given.json().path("roles").map { it.asText() }).containsExactly(Roles.PRODUCT_OWNER)
        assertThat(call(vic, "GET", "/api/auth/me").json().path("roles").map { it.asText() }).contains(Roles.PRODUCT_OWNER)
        assertThat(call(vic, "GET", "/api/delivery/config").json().path("actionRefusal").isNull).isTrue()
        assertThat(call(vic, "PUT", "/api/delivery/$inPlan/description", """{"description":"Mine now"}""").statusCode()).isEqualTo(200)
    }

    private fun task(
        key: String,
        phase: DeliveryPhase,
    ): UUID =
        TenantContext.run(web) {
            tasks
                .save(
                    DeliveryTask(
                        issueKey = key,
                        summary = "Refunds",
                        phases = "RESEARCH,DESIGN,PLAN,IMPLEMENT,REVIEW",
                        phase = phase,
                        phaseStatus = PhaseStatus.WAITING_APPROVAL,
                        source = TaskSource.CRUISE,
                        tracker = TaskTracker.NONE,
                        description = "Refund to the original card",
                    ),
                ).id!!
        }

    private fun setting(
        key: String,
        value: String,
    ) {
        jdbc.update(
            "INSERT INTO settings (key, value, category, encrypted, org_id, project_id) VALUES (?, ?, 'DELIVERY_SETTING', false, ?, ?)",
            key,
            value,
            web.orgId,
            web.projectId,
        )
        resolver.evict()
    }

    private fun user(email: String): User =
        users.save(User(email = email, authProvider = AuthProvider.GOOGLE, roles = mutableSetOf(requireNotNull(roles.findByName(Roles.USER)))))

    /** A call of [email]'s in web. */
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
}
