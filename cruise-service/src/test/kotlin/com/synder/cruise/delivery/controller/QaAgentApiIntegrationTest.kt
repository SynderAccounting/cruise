package com.synder.cruise.delivery.controller

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.domain.DeliveryAgent
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.external.service.AgentRegistryService
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.DeliveryService
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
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
import java.time.Instant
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
 * The QA agent's calls about the work it is doing, over HTTP with its token, in Acme with QA switched on: its log lines
 * and its heartbeat answer 204 and land on the task's Log tab and card — and are refused in the agent's words when the
 * task is not its to speak about. And the Approve it presses for a QA person: the card's own, credited to Anna, QA in
 * web, in the task's log and as her own row in the audit log — and refused for Dave, a developer there, and for Gabe, QA
 * in another organization.
 *
 * The application context is OrganizationGatesIntegrationTest's — a real port — so no new one starts.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class QaAgentApiIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var agents: DeliveryAgentRepository

    @Autowired lateinit var deliveryService: DeliveryService

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var dataSource: DataSource

    private val owner = "qa-api-owner@acme.example"
    private val anna = "qa-api-anna@acme.example"
    private val dave = "qa-api-dave@acme.example"
    private val gabe = "qa-api-gabe@globex.example"
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val agentToken = AgentRegistryService.generateToken()
    private val otherToken = AgentRegistryService.generateToken()

    private lateinit var fixture: TenancyFixture
    private lateinit var task: DeliveryTask
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()

    private val web get() = fixture.acmeWeb
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "qa-agent-api")
        organizations.save(fixture.acme.apply { qaEnabled = true })
        // The agents work for their owner while they reach the agents' projects: given both, with no role of their own.
        val ownerAccount = users.save(User(email = owner, authProvider = AuthProvider.GOOGLE))
        TenancyMembers(members, projectMembers, roles).join(
            ownerAccount,
            fixture.acme.id!!,
            projects = mapOf(web.projectId!! to emptySet(), fixture.acmeApi.projectId!! to emptySet()),
        )
        TenantContext.run(web) {
            agents.save(
                DeliveryAgent(
                    name = AGENT,
                    ownerEmail = owner,
                    phases = "TESTING,TEST_RESULT",
                    tokenHash = AgentRegistryService.sha256(agentToken),
                ),
            )
        }
        // A QA agent of Acme's other project.
        TenantContext.run(fixture.acmeApi) {
            agents.save(
                DeliveryAgent(
                    name = "qa-api-other-bot",
                    ownerEmail = owner,
                    phases = "TESTING,TEST_RESULT",
                    tokenHash = AgentRegistryService.sha256(otherToken),
                ),
            )
        }
        task = qaTask("QAAPI-1")
        val people = TenancyMembers(members, projectMembers, roles)
        people.join(person(anna, "Anna", "Tester"), fixture.acme.id!!, projects = mapOf(web.projectId!! to setOf(Roles.QA)))
        people.join(person(dave, "Dave", "Developer"), fixture.acme.id!!, projects = mapOf(web.projectId!! to setOf(Roles.DEVELOPER)))
        // QA too, but in another organization's project.
        people.join(person(gabe, "Gabe", "Globex"), fixture.globex.id!!, projects = mapOf(fixture.globexWeb.projectId!! to setOf(Roles.QA)))
    }

    @AfterEach
    fun tearDown() {
        // The approvals are audited in Acme: gone before Acme is.
        jdbc.update("DELETE FROM audit_logs WHERE org_id IN (?, ?)", fixture.acme.id, fixture.globex.id)
        listOf(owner, anna, dave, gabe).forEach { email -> users.findByEmail(email)?.let(users::delete) }
        fixture.close()
    }

    @Test
    fun `a QA agent's log lines and heartbeat answer 204 and reach the task's Log tab and its card`() {
        val id = task.id!!

        val answers =
            listOf(
                post("/api/agent/qa/$id/log", """{"phase":"TESTING","seq":1,"chunk":"environment is up\n"}"""),
                post("/api/agent/qa/$id/log", """{"phase":"TESTING","seq":1,"chunk":"environment is up\n"}"""),
                post("/api/agent/qa/$id/log", """{"phase":"testing","seq":2,"chunk":"signed in as qa+12"}"""),
                post("/api/agent/qa/$id/heartbeat", """{"phase":"TESTING","note":"checking the CSV export"}"""),
            )

        assertThat(answers.map { it.statusCode() }).containsOnly(204)
        assertThat(TenantContext.run(web) { tasks.findById(id).orElseThrow().logOutput })
            .describedAs("the repeated seq written once")
            .isEqualTo("[QA agent $AGENT] environment is up\n[QA agent $AGENT] signed in as qa+12\n")
        val card = TenantContext.run(web) { deliveryService.getById(id) }
        assertThat(card.qaAgentWorking?.agent).isEqualTo(AGENT)
        assertThat(card.qaAgentWorking?.phase).isEqualTo(DeliveryPhase.TESTING)
        assertThat(card.qaAgentWorking?.note).isEqualTo("checking the CSV export")
        assertThat(card.phase to card.phaseStatus).describedAs("nothing moved").isEqualTo(DeliveryPhase.TESTING to PhaseStatus.WAITING_APPROVAL)
        // A heartbeat names its phase, as a log chunk does: without one there is nothing to say it about.
        post("/api/agent/qa/$id/heartbeat", null).let {
            assertThat(
                it.statusCode() to message(it),
            ).isEqualTo(400 to "phase is required — the QA phase you are working on: PREPARATION, TESTING, TEST_RESULT")
        }
    }

    @Test
    fun `a QA agent may not speak about a phase it does not serve, nor about a task people own`() {
        val preparing = qaTask("QAAPI-2", phase = DeliveryPhase.PREPARATION)
        val handedOver = qaTask("QAAPI-3", handedOver = true)

        val offPhase = post("/api/agent/qa/${preparing.id}/heartbeat", """{"phase":"PREPARATION","note":"x"}""")
        val owned = post("/api/agent/qa/${handedOver.id}/log", """{"phase":"TESTING","seq":1,"chunk":"x"}""")

        assertThat(offPhase.statusCode() to message(offPhase)).isEqualTo(403 to "this agent is not enabled for PREPARATION")
        assertThat(owned.statusCode()).isEqualTo(409)
        assertThat(message(owned)).contains("handed over to people")
        assertThat(TenantContext.run(web) { tasks.findById(handedOver.id!!).orElseThrow().logOutput }).isNull()
    }

    @Test
    fun `a QA log chunk over 64 KB is a 413 that says so, and an empty one a 400`() {
        val big = "x".repeat(64 * 1024 + 1)

        val tooBig = post("/api/agent/qa/${task.id}/log", """{"phase":"TESTING","seq":1,"chunk":"$big"}""")
        val empty = post("/api/agent/qa/${task.id}/log", """{"phase":"TESTING","seq":2,"chunk":""}""")

        assertThat(tooBig.statusCode()).isEqualTo(413)
        // 65537 bytes of text, and the agent's mark and a line break on its one line.
        assertThat(message(tooBig))
            .startsWith("a log chunk may be at most 64 KB as written")
            .contains("comes to ${65537 + "[QA agent $AGENT] ".length + 1}")
        assertThat(empty.statusCode() to message(empty)).isEqualTo(400 to "chunk is empty — send the lines to log")
        assertThat(TenantContext.run(web) { tasks.findById(task.id!!).orElseThrow().logOutput }).isNull()
    }

    @Test
    fun `a QA log chunk without its seq is a 400 naming the field`() {
        val answer = post("/api/agent/qa/${task.id}/log", """{"phase":"TESTING","chunk":"x"}""")

        assertThat(answer.statusCode()).isEqualTo(400)
        assertThat(message(answer)).contains("seq")
    }

    /** Testing approved while the agent still writes about it: its lines and its heartbeat are refused, and nothing lands. */
    @Test
    fun `a log line or heartbeat about a phase the task is not in is a 409, and one with no phase a 400`() {
        val id = task.id!!

        val answers =
            listOf(
                post("/api/agent/qa/$id/log", """{"phase":"TEST_RESULT","seq":1,"chunk":"summary"}"""),
                post("/api/agent/qa/$id/heartbeat", """{"phase":"TEST_RESULT"}"""),
                post("/api/agent/qa/$id/log", """{"seq":1,"chunk":"x"}"""),
            )

        assertThat(answers.map { it.statusCode() }).containsExactly(409, 409, 400)
        assertThat(message(answers[0])).isEqualTo(
            "QAAPI-1 is in TESTING, not TEST_RESULT — that phase was approved or left meanwhile; its lines were not written",
        )
        assertThat(message(answers[2])).startsWith("phase is required")
        assertThat(TenantContext.run(web) { tasks.findById(id).orElseThrow().logOutput }).isNull()
        assertThat(TenantContext.run(web) { deliveryService.getById(id) }.qaAgentWorking).isNull()
    }

    /** The task is web's: an agent registered in api finds no such task, whichever call it makes. */
    @Test
    fun `an agent of another project gets 404 on approve, log and heartbeat`() {
        val id = task.id!!

        val answers =
            listOf(
                post("/api/agent/qa/$id/phase/TESTING/approve", """{"approvedBy":"$anna"}""", otherToken),
                post("/api/agent/qa/$id/log", """{"phase":"TESTING","seq":1,"chunk":"x"}""", otherToken),
                post("/api/agent/qa/$id/heartbeat", """{"phase":"TESTING"}""", otherToken),
            )

        assertThat(answers.map { it.statusCode() to message(it) }).containsOnly(404 to "unknown task")
        val untouched = TenantContext.run(web) { tasks.findById(id).orElseThrow() }
        assertThat(untouched.phase to untouched.logOutput).isEqualTo(DeliveryPhase.TESTING to null)
    }

    @Test
    fun `an Approve the agent presses for a QA person is the card's own, credited to her in the log and the audit log`() {
        val id = task.id!!

        // Typed in another case: the account is found all the same, and credited as it has its email.
        val answer = post("/api/agent/qa/$id/phase/testing/approve", """{"approvedBy":"${anna.uppercase()}"}""")

        assertThat(answer.statusCode()).isEqualTo(200)
        val body = answer.json()
        assertThat(listOf("approved", "phase", "taskClosed", "approvedBy").map { body.path(it).asText() })
            .containsExactly("TESTING", "TEST_RESULT", "false", anna)
        val moved = TenantContext.run(web) { tasks.findById(id).orElseThrow() }
        assertThat(moved.phase to moved.phaseStatus).isEqualTo(DeliveryPhase.TEST_RESULT to PhaseStatus.WAITING_APPROVAL)
        assertThat(moved.logOutput).isEqualTo("Approved by Anna Tester ($anna) through QA agent $AGENT — TESTING → TEST_RESULT\n")
        // Her own row — in her activity — in web, where the agent's call ran and where she was checked as QA.
        val audited = audited()
        assertThat(audited).hasSize(1)
        assertThat(audited.single()["username"]).isEqualTo(anna)
        assertThat(audited.single()["outcome"]).isEqualTo("SUCCESS")
        assertThat(audited.single()["project_id"]).isEqualTo(web.projectId)
        assertThat(audited.single()["details"] as String)
            .contains("Approved TESTING of QAAPI-1 for Anna Tester ($anna) through QA agent $AGENT")
    }

    /**
     * Every refusal is the agent's row in the audit log, never the person's it named: a FAILURE under Anna's name would
     * credit her with a decision nobody recorded. Nobody outside web learns why they were refused.
     */
    @Test
    fun `an Approve is refused - without the QA role, for anyone outside the project, or off the task's phase - as the agent's`() {
        val id = task.id!!
        val handedOver = qaTask("QAAPI-4", handedOver = true)
        val devTested = qaTask("QAAPI-5", labels = "dev.testing")

        val refused =
            listOf(
                post("/api/agent/qa/$id/phase/TESTING/approve", """{"approvedBy":"$dave"}"""),
                post("/api/agent/qa/${devTested.id}/phase/TESTING/approve", """{"approvedBy":"$dave"}"""),
                post("/api/agent/qa/$id/phase/TESTING/approve", """{"approvedBy":"$gabe"}"""),
                post("/api/agent/qa/$id/phase/TESTING/approve", """{"approvedBy":"nobody@acme.example"}"""),
                post("/api/agent/qa/$id/phase/TESTING/approve", "{}"),
                post("/api/agent/qa/$id/phase/IMPLEMENT/approve", """{"approvedBy":"$anna"}"""),
                post("/api/agent/qa/$id/phase/PREPARATION/approve", """{"approvedBy":"$anna"}"""),
                post("/api/agent/qa/$id/phase/TEST_RESULT/approve", """{"approvedBy":"$anna"}"""),
                post("/api/agent/qa/${handedOver.id}/phase/TESTING/approve", """{"approvedBy":"$anna"}"""),
            ).map { it.statusCode() to message(it) }

        assertThat(refused.map { it.first }).containsExactly(422, 422, 422, 422, 400, 400, 403, 409, 409)
        assertThat(refused[0].second).startsWith("$dave has no QA role here")
        assertThat(refused[1].second).describedAs("the dev-testing label names nobody").startsWith("$dave has no QA role here")
        assertThat(refused.subList(2, 4).map { it.second }).containsExactly(
            "$gabe cannot approve this phase in this project",
            "nobody@acme.example cannot approve this phase in this project",
        )
        assertThat(refused[4].second).contains("approvedBy is required")
        assertThat(refused[7].second).contains("is in TESTING, not TEST_RESULT")
        assertThat(refused[8].second).contains("handed over to people")
        val unmoved = TenantContext.run(web) { tasks.findById(id).orElseThrow() }
        assertThat(unmoved.phase).isEqualTo(DeliveryPhase.TESTING)
        assertThat(unmoved.logOutput).isNull()
        assertThat(audited().map { it["username"] to it["outcome"] }).hasSize(9).containsOnly(AGENT to "FAILURE")
        listOf(anna, dave, gabe).forEach { person ->
            assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_logs WHERE username = ?", Int::class.java, person))
                .describedAs(person)
                .isZero()
        }
    }

    /** A task of web's in [phase], waiting for a person as a QA phase does; [handedOver] gives it to people, [labels] are Jira's. */
    private fun qaTask(
        key: String,
        phase: DeliveryPhase = DeliveryPhase.TESTING,
        handedOver: Boolean = false,
        labels: String? = null,
    ): DeliveryTask =
        TenantContext.run(web) {
            tasks.save(
                DeliveryTask(
                    issueKey = key,
                    summary = "checkout",
                    phases = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT",
                    phase = phase,
                    phaseStatus = PhaseStatus.WAITING_APPROVAL,
                ).apply {
                    if (handedOver) qaHandedOverAt = Instant.now()
                    jiraLabels = labels
                },
            )
        }

    private fun person(
        email: String,
        firstName: String,
        lastName: String,
    ): User = users.save(User(email = email, firstName = firstName, lastName = lastName, authProvider = AuthProvider.GOOGLE))

    /** The audit rows of approvals in Acme, oldest first. */
    private fun audited(): List<Map<String, Any?>> =
        jdbc.queryForList(
            "SELECT username, outcome, details, project_id FROM audit_logs WHERE org_id = ? AND action = 'approve phase' ORDER BY timestamp",
            fixture.acme.id,
        )

    /** A POST of an agent — web's QA agent unless another [token] is given; no [body] sends none. */
    private fun post(
        path: String,
        body: String?,
        token: String = agentToken,
    ): HttpResponse<String> =
        http.send(
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Authorization", "Bearer $token")
                .header("Content-Type", "application/json")
                .POST(body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    private fun HttpResponse<String>.json(): JsonNode = json.readTree(body())

    private fun message(response: HttpResponse<String>): String = response.json().path("message").asText()

    private companion object {
        const val AGENT = "qa-api-bot"
    }
}
