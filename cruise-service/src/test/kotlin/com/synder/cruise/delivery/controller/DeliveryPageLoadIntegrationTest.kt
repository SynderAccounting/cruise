package com.synder.cruise.delivery.controller

import com.synder.cruise.delivery.docs.domain.ResearchConflict
import com.synder.cruise.delivery.docs.repository.ResearchConflictRepository
import com.synder.cruise.delivery.domain.DeliveryAgent
import com.synder.cruise.delivery.domain.DeliveryFeedback
import com.synder.cruise.delivery.domain.DeliveryInsight
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryPhaseTiming
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.JiraHandover
import com.synder.cruise.delivery.domain.JiraHandoverTrigger
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.external.service.EXTERNAL_WORKER_ID
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.repository.JiraHandoverRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.delivery.service.DeliveryTaskWriter
import com.synder.cruise.notifications.QuestionKind
import com.synder.cruise.notifications.slack.domain.SlackQuestion
import com.synder.cruise.notifications.slack.repository.SlackQuestionRepository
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
import jakarta.persistence.EntityManagerFactory
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.hibernate.SessionFactory
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/**
 * What a page of the delivery list costs the database, read over HTTP as a developer of Acme's web. Each task has two
 * repositories, a phase on the clock, a change request, an insight, a run, an owner who reaches the project and a long log.
 * A page of twelve takes the statements a page of three takes: the tasks' collections, runs and owners are read once for
 * the page, and the project's settings, unset ones included, come from memory after the first read. No statement reads a
 * task's log.
 *
 * The cards whose state reads more — a hand-over, Research conflicts asked in Slack, a review an agent runs, an
 * implementation an agent runs, a failed implementation — cost the page what one card of each costs, however many there are.
 *
 * The context is QaAgentApiIntegrationTest's — a real port, Quartz off — so no new one starts.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class DeliveryPageLoadIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var taskWriter: DeliveryTaskWriter

    @Autowired lateinit var executions: PhaseExecutionRepository

    @Autowired lateinit var handovers: JiraHandoverRepository

    @Autowired lateinit var conflicts: ResearchConflictRepository

    @Autowired lateinit var questions: SlackQuestionRepository

    @Autowired lateinit var agents: DeliveryAgentRepository

    @Autowired lateinit var dataSource: DataSource

    @Autowired lateinit var entityManagerFactory: EntityManagerFactory

    private val dev = "delivery-page-dev@acme.example"

    private lateinit var fixture: TenancyFixture
    private val http = HttpClient.newHttpClient()
    private val json = JsonMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"
    private val web get() = fixture.acmeWeb

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "delivery-page")
        val account =
            users.save(
                User(
                    email = dev,
                    firstName = "Page",
                    lastName = "Reader",
                    authProvider = AuthProvider.GOOGLE,
                    roles = mutableSetOf(requireNotNull(roles.findByName(Roles.USER))),
                ),
            )
        TenancyMembers(members, projectMembers, roles).join(account, fixture.acme.id!!, projects = mapOf(web.projectId!! to setOf(Roles.DEVELOPER)))
    }

    @AfterEach
    fun tearDown() {
        jdbc.update("DELETE FROM audit_logs WHERE username = ?", dev)
        fixture.close()
        users.findByEmail(dev)?.let(users::delete)
    }

    @Test
    fun `a page of twelve tasks takes the statements a page of three takes, and none of them reads a task's log`() {
        (1..3).forEach(::task)
        // The first read of the page reads the project's settings; later reads find them in memory.
        assertThat(page().size).isEqualTo(3)
        val three = statementsOfPage()
        (4..12).forEach(::task)

        val twelve = statementsOfPage()

        println("GET /api/delivery/page: $three SQL statements for 3 tasks, $twelve for 12")
        assertThat(twelve).describedAs("12 tasks: $twelve statements, 3 tasks: $three").isEqualTo(three)
        val loaded =
            entityManagerFactory.metamodel
                .entity(DeliveryTask::class.java)
                .attributes
                .map { it.name }
        assertThat(loaded).describedAs("what a task's row is read with").isNotEmpty().doesNotContain("logOutput")
    }

    /** A page reads its tasks' change requests by their task in one statement: an index on the task serves it, as the other collections have. */
    @Test
    fun `the tasks' change requests are read through an index on their task`() {
        assertThat(jdbc.queryForObject("SELECT indexdef FROM pg_indexes WHERE indexname = 'idx_delivery_feedback_task'", String::class.java))
            .contains("ON public.delivery_feedback")
            .endsWith("(task_id)")
    }

    /** What is read once for the page is each card's own: its repositories, clock, change request, insight, run and owner. */
    @Test
    fun `each card of the page shows its own collections, run and owner`() {
        (1..2).forEach(::task)

        val cards = page().associateBy { it.path("issueKey").asString() }

        assertThat(cards.keys).containsExactlyInAnyOrder("DPL-1", "DPL-2")
        cards.forEach { (key, card) ->
            val n = key.removePrefix("DPL-")
            assertThat(card.path("repoTargets").values().map { it.path("repo").asString() }).describedAs(key).containsExactly("api", "web-app")
            assertThat(card.path("repoTargets").values().map { it.path("prUrl").stringValue(null) })
                .describedAs(key)
                .containsExactly(null, "https://github.com/acme/web-app/pull/$n")
            assertThat(card.path("phaseTimings").values().map { it.path("phase").asString() }).describedAs(key).containsExactly("IMPLEMENT")
            assertThat(
                card.path("feedbackHistory").values().map { it.path("comment").asString() },
            ).describedAs(key).containsExactly("Refund in two steps")
            assertThat(
                card.path("insights").values().map { it.path("summary").asString() },
            ).describedAs(key).containsExactly("Refunds are idempotent")
            assertThat(card.path("phaseRunners").has("IMPLEMENT")).describedAs(key).isTrue()
            assertThat(card.path("githubOwnerEmail").asString()).describedAs(key).isEqualTo(dev)
            assertThat(card.path("githubTokenOwner").isNull).describedAs("$key: no token saved, the bot's work").isTrue()
        }
    }

    /**
     * Each state that reads more than the cards above costs the page nothing more for its second, third and fourth card: its
     * hand-overs, conflicts, Slack questions, implementers and agents are read once for the page, its open agent runs come with
     * the runs, and a failed implementation looks for its document on disk, with no statement.
     */
    @Test
    fun `four cards of each state that reads more take the statements one card of each takes`() {
        agent()
        cardsOfEachState(1)
        // The first read of the page reads the project's settings; later reads find them in memory.
        assertThat(page().size).isEqualTo(STATES)
        val one = statementsOfPage()
        (2..4).forEach(::cardsOfEachState)

        val four = statementsOfPage()

        println("GET /api/delivery/page: $one SQL statements for one card of each state, $four for four of each")
        assertThat(four).describedAs("four of each: $four statements, one of each: $one").isEqualTo(one)
    }

    /** What is read once for the page is each card's own: its hand-over, its conflicts and their answer, who runs its review, its agent's run. */
    @Test
    fun `each card of the page shows its own hand-over, conflicts, reviewer and agent run`() {
        agent()
        (1..2).forEach(::cardsOfEachState)

        val cards = page().associateBy { it.path("issueKey").asString() }

        assertThat(cards).hasSize(2 * STATES)
        (1..2).forEach { n ->
            val review = cards.getValue("DPR-$n")
            assertThat(review.path("jiraHandover").path("state").asString()).describedAs("DPR-$n").isEqualTo("FAILED")
            assertThat(review.path("jiraHandover").path("error").asString()).isEqualTo("Jira did not take the fields of DPR-$n")
            assertThat(review.path("reviewByAgent").asBoolean()).describedAs("DPR-$n: its implementer runs its review").isTrue()
            val research = cards.getValue("DPC-$n").path("researchConflicts")
            assertThat(research.path("conflicts").values().map { it.asString() }).describedAs("DPC-$n").containsExactly("DPC-$n: a vs b")
            assertThat(research.path("askedInSlack").asBoolean()).describedAs("DPC-$n: asked for the run before, same conflicts").isTrue()
            assertThat(research.path("answer").asString()).isEqualTo("Take b for DPC-$n")
            val byAgent = cards.getValue("DPX-$n")
            assertThat(byAgent.path("externalImplement").asBoolean()).describedAs("DPX-$n").isTrue()
            assertThat(absent(byAgent.path("jiraHandover"))).describedAs("DPX-$n hands over after REVIEW").isTrue()
            val handingOver = cards.getValue("DPH-$n")
            assertThat(handingOver.path("jiraHandover").path("state").asString()).describedAs("DPH-$n").isEqualTo("RUNNING")
            assertThat(handingOver.path("externalImplement").asBoolean()).describedAs("DPH-$n: no agent run").isFalse()
            val failed = cards.getValue("DPF-$n")
            assertThat(failed.path("approvableDespiteFailure").asBoolean()).describedAs("DPF-$n: api has no implement.md").isFalse()
            assertThat(absent(failed.path("researchConflicts"))).describedAs("DPF-$n").isTrue()
        }
    }

    /** How many JDBC statements one read of the page takes, the request's own sign-in included, as Hibernate counts them. */
    private fun statementsOfPage(): Long {
        val statistics = entityManagerFactory.unwrap(SessionFactory::class.java).statistics
        statistics.isStatisticsEnabled = true
        statistics.clear()
        try {
            assertThat(page().size).isPositive()
            return statistics.prepareStatementCount
        } finally {
            statistics.isStatisticsEnabled = false
        }
    }

    private fun page() =
        HttpRequest
            .newBuilder(URI("$base/api/delivery/page?size=50&mine=false"))
            .header("Authorization", "Bearer ${tokens.accessTokenOf(dev, users)}")
            .header("X-Cruise-Project", "web")
            .GET()
            .build()
            .let { http.send(it, HttpResponse.BodyHandlers.ofString()) }
            .also { assertThat(it.statusCode()).describedAs(it.body()).isEqualTo(200) }
            .let {
                json
                    .readTree(it.body())
                    .path("items")
                    .values()
                    .toList()
            }

    private fun absent(node: JsonNode) = node.isNull || node.isMissingNode

    /** The project's agent: it serves IMPLEMENT and REVIEW. */
    private fun agent() = TenantContext.run(web) { agents.save(DeliveryAgent(name = AGENT, ownerEmail = dev, phases = "IMPLEMENT,REVIEW")) }

    /**
     * Card [n] of each state that reads more ([STATES] of them): REVIEW waiting after its hand-over failed, its IMPLEMENT the
     * agent's (DPR); Research waiting with conflicts its earlier run named and Slack asked about (DPC); IMPLEMENT on the agent
     * (DPX); IMPLEMENT with no REVIEW after it, handing over (DPH); IMPLEMENT failed with a pull request on one of its two
     * repositories (DPF).
     */
    private fun cardsOfEachState(n: Int) {
        TenantContext.run(web) {
            val review = stored("DPR-$n", DeliveryPhase.REVIEW, PhaseStatus.WAITING_APPROVAL)
            agentRun(review, ExecutionState.COMPLETED)
            handovers.save(
                JiraHandover(review.id!!, DeliveryPhase.REVIEW, JiraHandoverTrigger.APPROVE, requestedBy = dev).apply {
                    fail("Jira did not take the fields of DPR-$n")
                },
            )

            val research =
                stored("DPC-$n", DeliveryPhase.RESEARCH, PhaseStatus.WAITING_APPROVAL, "RESEARCH,PLAN,IMPLEMENT") { task ->
                    task.phaseTimings +=
                        DeliveryPhaseTiming(taskId = task.id!!, phase = DeliveryPhase.RESEARCH, startedAt = Instant.now().minusSeconds(3_600))
                }
            val asked = conflicts.save(ResearchConflict(research.id!!, "DPC-$n: a vs b", "local"))
            jdbc.update("UPDATE research_conflicts SET created_at = created_at - interval '1 minute' WHERE id = ?", asked.id)
            conflicts.save(ResearchConflict(research.id!!, "DPC-$n: a vs b", "local"))
            questions.save(
                SlackQuestion(research.id!!, QuestionKind.RESEARCH, asked.id!!, "CPAGE", "1764763200.$n").apply {
                    answerText = "Take b for DPC-$n"
                    answeredBy = dev
                    answeredAt = Instant.now()
                },
            )

            agentRun(stored("DPX-$n", DeliveryPhase.IMPLEMENT, PhaseStatus.RUNNING), ExecutionState.CLAIMED)

            val handingOver = stored("DPH-$n", DeliveryPhase.IMPLEMENT, PhaseStatus.RUNNING, "PLAN,IMPLEMENT")
            handovers.save(JiraHandover(handingOver.id!!, DeliveryPhase.IMPLEMENT, JiraHandoverTrigger.APPROVE, requestedBy = dev))

            stored("DPF-$n", DeliveryPhase.IMPLEMENT, PhaseStatus.FAILED) { task ->
                task.repoTargets += DeliveryRepoTarget(taskId = task.id!!, repo = "api", branch = "feature/DPF-$n")
            }
        }
    }

    /** Task [key] of Acme's web in [phase], [status], with a pull request on web-app. */
    private fun stored(
        key: String,
        phase: DeliveryPhase,
        status: PhaseStatus,
        phases: String = "PLAN,IMPLEMENT,REVIEW",
        complete: (DeliveryTask) -> Unit = {},
    ): DeliveryTask =
        taskWriter.create(
            DeliveryTask(
                issueKey = key,
                summary = "Refunds $key",
                phases = phases,
                phase = phase,
                phaseStatus = status,
                startedBy = dev,
                operatorEmail = dev,
            ),
        ) { task ->
            task.repoTargets +=
                DeliveryRepoTarget(taskId = task.id!!, repo = "web-app", branch = "feature/$key", prUrl = "https://github.com/acme/web-app/pull/1")
            complete(task)
        }

    /** [task]'s IMPLEMENT run on the agent, [state]. */
    private fun agentRun(
        task: DeliveryTask,
        state: ExecutionState,
    ) = executions.save(
        PhaseExecution(
            taskId = task.id,
            kind = ExecutionKind.PHASE,
            issueKey = task.issueKey,
            repo = "web-app",
            phaseKey = DeliveryPhase.IMPLEMENT.name,
            workerId = EXTERNAL_WORKER_ID,
            state = state,
            claimedBy = AGENT,
            startedAt = Instant.now(),
        ),
    )

    /** Task DPL-[n] of Acme's web, waiting for its Implement to be approved, with everything a card shows. */
    private fun task(n: Int) {
        val key = "DPL-$n"
        TenantContext.run(web) {
            val stored =
                taskWriter.create(
                    DeliveryTask(
                        issueKey = key,
                        summary = "Refunds $n",
                        phases = "PLAN,IMPLEMENT,REVIEW",
                        phase = DeliveryPhase.IMPLEMENT,
                        phaseStatus = PhaseStatus.WAITING_APPROVAL,
                        startedBy = dev,
                        operatorEmail = dev,
                    ),
                ) { task ->
                    val id = task.id!!
                    task.repoTargets +=
                        DeliveryRepoTarget(taskId = id, repo = "web-app", branch = "feature/$key", prUrl = "https://github.com/acme/web-app/pull/$n")
                    task.repoTargets += DeliveryRepoTarget(taskId = id, repo = "api", branch = "feature/$key")
                    task.phaseTimings += DeliveryPhaseTiming(taskId = id, phase = DeliveryPhase.IMPLEMENT, startedAt = Instant.now())
                    task.feedbackHistory += DeliveryFeedback(taskId = id, phase = DeliveryPhase.PLAN, author = dev, comment = "Refund in two steps")
                    task.insights += DeliveryInsight(taskId = id, phase = DeliveryPhase.PLAN, source = "plan", summary = "Refunds are idempotent")
                }
            executions.save(
                PhaseExecution(
                    taskId = stored.id,
                    kind = ExecutionKind.PHASE,
                    issueKey = key,
                    repo = "web-app",
                    phaseKey = DeliveryPhase.IMPLEMENT.name,
                    state = ExecutionState.COMPLETED,
                    startedAt = Instant.now(),
                ),
            )
            jdbc.update("UPDATE delivery_tasks SET log_output = ? WHERE id = ?", "a line of the session's output\n".repeat(2_000), stored.id)
        }
    }

    private companion object {
        const val AGENT = "page-agent"

        /** How many states [cardsOfEachState] makes a card of. */
        const val STATES = 5
    }
}
