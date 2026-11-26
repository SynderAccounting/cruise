package com.synder.cruise.dashboard

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryPhaseTiming
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.repository.DeliveryPhaseTimingRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.security.accessTokenOf
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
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
import java.time.Instant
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
 * The Dashboard's three parts end to end: a real server, real requests with a manager's token, each naming the project the
 * page is open in. Acme's web has a task of each kind; Acme's api has one waiting task that web's Dashboard must not count.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class DashboardApiIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var timings: DeliveryPhaseTimingRepository

    private val boss = "dashboard-api-boss@acme.example"

    private lateinit var fixture: TenancyFixture
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()

    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "dashboard-api")
        TenancyMembers(members, projectMembers, roles).join(
            users.save(User(email = boss, authProvider = AuthProvider.GOOGLE, roles = mutableSetOf(requireNotNull(roles.findByName(Roles.USER))))),
            fixture.acme.id!!,
            manager = true,
        )
        TenantContext.run(fixture.acmeWeb) {
            val review =
                tasks.save(
                    DeliveryTask(
                        issueKey = "WEB-1",
                        summary = "Waits for its review",
                        phase = DeliveryPhase.REVIEW,
                        phaseStatus = PhaseStatus.WAITING_APPROVAL,
                        operatorEmail = boss,
                    ),
                )
            timings.save(
                DeliveryPhaseTiming(review.id!!, DeliveryPhase.REVIEW, Instant.parse("2026-11-10T08:00:00Z"), Instant.parse("2026-11-10T09:00:00Z")),
            )
            tasks.save(DeliveryTask(issueKey = "WEB-2", summary = "Failed", phase = DeliveryPhase.IMPLEMENT, phaseStatus = PhaseStatus.FAILED))
            tasks.save(DeliveryTask(issueKey = "WEB-3", summary = "Runs", phase = DeliveryPhase.PLAN, phaseStatus = PhaseStatus.RUNNING))
            val done =
                tasks.save(
                    DeliveryTask(
                        issueKey = "WEB-4",
                        summary = "Done in September",
                        phase = DeliveryPhase.DONE,
                        phaseStatus = PhaseStatus.COMPLETED,
                        startedAt = Instant.parse("2026-09-01T00:00:00Z"),
                        completedAt = Instant.parse("2026-09-03T00:00:00Z"),
                    ),
                )
            timings.save(
                DeliveryPhaseTiming(done.id!!, DeliveryPhase.RESEARCH, Instant.parse("2026-09-01T00:00:00Z"), Instant.parse("2026-09-01T12:00:00Z")),
            )
        }
        TenantContext.run(fixture.acmeApi) {
            tasks.save(
                DeliveryTask(
                    issueKey = "API-1",
                    summary = "Another project's",
                    phase = DeliveryPhase.REVIEW,
                    phaseStatus = PhaseStatus.WAITING_APPROVAL,
                ),
            )
        }
    }

    @AfterEach
    fun tearDown() {
        listOf(fixture.acmeWeb, fixture.acmeApi).forEach { tenant -> TenantContext.run(tenant) { tasks.deleteAll(tasks.findAll()) } }
        users.findByEmail(boss)?.let(users::delete)
        fixture.close()
    }

    @Test
    fun `now counts the open project's tasks alone and lists the ones a person must act on`() {
        val now = call(fixture.acmeWeb, "/api/dashboard/now")

        assertThat(now.statusCode()).describedAs(now.body()).isEqualTo(200)
        val body = now.json()
        assertThat(body.path("waitingForPerson").asInt()).isEqualTo(1)
        assertThat(body.path("failed").asInt()).isEqualTo(1)
        assertThat(body.path("running").asInt()).isEqualTo(1)
        assertThat(body.path("waiting").map { it.path("issueKey").asText() }).containsExactlyInAnyOrder("WEB-1", "WEB-2")
        val review = body.path("waiting").first { it.path("issueKey").asText() == "WEB-1" }
        assertThat(review.path("since").asText()).describedAs("since its phase finished").isEqualTo("2026-11-10T09:00:00Z")
        assertThat(review.path("mine").asBoolean()).describedAs("run under the caller's name").isTrue()
    }

    @Test
    fun `over time answers the period by month with days as plain dates, and the done task's time split`() {
        val answer = call(fixture.acmeWeb, "/api/dashboard/over-time?from=2026-08-01&to=2026-10-31")

        assertThat(answer.statusCode()).describedAs(answer.body()).isEqualTo(200)
        val body = answer.json()
        assertThat(body.path("unit").asText()).isEqualTo("MONTH")
        assertThat(body.path("from").asText()).isEqualTo("2026-08-01")
        assertThat(body.path("buckets").map { it.path("from").asText() }).containsExactly("2026-08-01", "2026-09-01", "2026-10-01")
        assertThat(body.path("buckets").map { it.path("done").asInt() }).containsExactly(0, 1, 0)
        assertThat(body.path("avgHours").asDouble()).isEqualTo(48.0)
        assertThat(body.path("insideHours").asDouble()).isEqualTo(12.0)
        assertThat(body.path("betweenHours").asDouble()).isEqualTo(36.0)
        assertThat(body.path("longestPhases").map { it.path("phase").asText() }).containsExactly("RESEARCH")
    }

    @Test
    fun `a period that ends before it starts is refused with why`() {
        val refused = call(fixture.acmeWeb, "/api/dashboard/over-time?from=2026-10-01&to=2026-09-01")

        assertThat(refused.statusCode()).isEqualTo(400)
        assertThat(refused.body()).contains("2026-10-01").contains("2026-09-01")
    }

    @Test
    fun `the connections answer with every check's state and when they were checked`() {
        val answer = call(fixture.acmeWeb, "/api/dashboard/connections")

        assertThat(answer.statusCode()).describedAs(answer.body()).isEqualTo(200)
        val body = answer.json()
        assertThat(body.path("integrations").path("github").asText()).isIn("UP", "DOWN")
        assertThat(Instant.parse(body.path("checkedAt").asText())).isBeforeOrEqualTo(Instant.now())
    }

    /** A request of the manager's in [project], as the UI makes it: their token and the project the page is open in. */
    private fun call(
        project: Tenant,
        path: String,
    ): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Authorization", "Bearer ${tokens.accessTokenOf(boss, users)}")
                .header("X-Cruise-Project", project.projectId.toString())
                .GET()
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.json(): JsonNode = json.readTree(body())
}
