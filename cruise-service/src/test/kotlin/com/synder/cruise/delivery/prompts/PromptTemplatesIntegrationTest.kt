package com.synder.cruise.delivery.prompts

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.engine.EngineId
import com.synder.cruise.delivery.execution.ExecutionSpec
import com.synder.cruise.delivery.execution.SessionPrompts
import com.synder.cruise.delivery.prompts.service.PromptTemplateResolverService
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.delivery.service.PhasePromptBuilder
import com.synder.cruise.delivery.service.PhasePromptGoldenTest
import com.synder.cruise.delivery.service.PromptGoldens
import com.synder.cruise.security.accessTokenOf
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.SeedTenancy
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
 * Editable prompts over HTTP, on Acme (web, api) and Globex (web) from [TenancyFixture]: Bea manages Acme, Lena leads Acme's
 * web, Dev develops on Acme's web and api, Dan manages Globex. And the seed organization's seeded templates, read back through the
 * database, render the seed project's prompts exactly as they were.
 *
 * The context is IntegrationAvailabilityIntegrationTest's — a real port — so no new one starts.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class PromptTemplatesIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var dataSource: DataSource

    @Autowired lateinit var promptTemplateResolverService: PromptTemplateResolverService

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var executions: PhaseExecutionRepository

    @Autowired lateinit var sessionPrompts: SessionPrompts

    private val bea = "prompts-bea@acme.example"
    private val lena = "prompts-lena@acme.example"
    private val dev = "prompts-dev@acme.example"
    private val dan = "prompts-dan@globex.example"

    private lateinit var fixture: TenancyFixture
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"
    private val acme get() = fixture.acme.id!!
    private val web get() = fixture.acmeWeb.projectId!!

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "prompts")
        val join = TenancyMembers(members, projectMembers, roles)
        join.join(user(bea), acme, manager = true)
        join.join(user(lena), acme, projects = mapOf(web to setOf(Roles.LEAD)))
        join.join(user(dev), acme, projects = mapOf(web to setOf(Roles.DEVELOPER), fixture.acmeApi.projectId!! to setOf(Roles.DEVELOPER)))
        join.join(user(dan), fixture.globex.id!!, manager = true)
    }

    @AfterEach
    fun tearDown() {
        jdbc.update("DELETE FROM audit_logs WHERE org_id IN (?, ?)", acme, fixture.globex.id)
        jdbc.update("DELETE FROM audit_logs WHERE username IN (?, ?, ?, ?)", bea, lena, dev, dan)
        fixture.close()
        listOf(bea, lena, dev, dan).forEach { users.findByEmail(it)?.let(users::delete) }
    }

    // ── A project whose organization wrote no template of its own ─────────────────────────────────────────────────────────────────

    @Test
    fun `a project whose organization wrote no template reads the built-in ones, and its prompts are the golden ones`() {
        val seed = promptTemplateResolverService.forProject(SeedTenancy.PROJECT_ID)

        for (key in PromptKey.entries) {
            assertThat(seed[key]).isEqualTo(PromptTemplate(key, PromptTemplates.BUILT_IN.body(key), PromptSource.BUILTIN, null))
        }
        for ((name, case) in PhasePromptGoldenTest.phaseCases()) {
            PromptGoldens.assertGolden(name, PhasePromptGoldenTest.render(case, seed))
        }
        PromptGoldens.assertGolden(
            "side/policies/code-session",
            PhasePromptBuilder.codeSessionPolicies(runTests = true, templates = seed, documentsOnBranch = true),
        )
        PromptGoldens.assertGolden(
            "side/policies/code-session-tests-off",
            PhasePromptBuilder.codeSessionPolicies(runTests = false, templates = seed, documentsOnBranch = true),
        )
    }

    // ── Who reads and writes which level ───────────────────────────────────────────────────────────────────────────

    @Test
    fun `a project's prompts are a manager's or the project's lead's to read and change - a developer sees them only as applied`() {
        val task = task(fixture.acmeWeb, "ACM-5", DeliveryPhase.PLAN)
        assertThat(call(dev, "GET", "/api/prompts?level=PROJECT", project = "web").statusCode()).isEqualTo(403)
        assertThat(call(dev, "GET", "/api/prompts/REVIEW/history?level=PROJECT", project = "web").statusCode()).isEqualTo(403)
        assertThat(call(dev, "POST", "/api/prompts/RESEARCH/preview", """{"taskId":"$task"}""", "web").statusCode()).isEqualTo(403)
        assertThat(call(dev, "GET", "/api/delivery/$task/prompts/${UUID.randomUUID()}", project = "web").statusCode())
            .describedAs("the prompts a task's sessions were started with stay every member's: past the gate, to a run that is not there")
            .isEqualTo(404)
        assertThat(call(bea, "GET", "/api/prompts?level=PROJECT", project = "web").statusCode()).isEqualTo(200)

        val read = call(lena, "GET", "/api/prompts?level=PROJECT", project = "web")

        assertThat(read.statusCode()).describedAs(read.body()).isEqualTo(200)
        val views = read.json()
        assertThat(views.map { it.path("key").asText() }).containsExactlyElementsOf(PromptKey.entries.map { it.name })
        assertThat(views.map { it.path("effective").path("source").asText() }.toSet()).containsExactly("BUILTIN")
        assertThat(views.map { it.path("canEdit").asBoolean() }.toSet()).containsExactly(true)
        val research = views.first { it.path("key").asText() == "RESEARCH" }
        assertThat(research.path("own").isNull).isTrue()
        assertThat(research.path("builtin").asText()).isEqualTo(PromptTemplateCatalog.builtin(PromptKey.RESEARCH))
        assertThat(research.path("differsFromBuiltin").asBoolean()).isFalse()
        assertThat(research.path("placeholders").map { it.path("name").asText() to it.path("required").asBoolean() })
            .contains("CONTEXT" to true, "ISSUE_KEY" to false, "DOCUMENT_FILING" to true)

        assertThat(call(dev, "PUT", "/api/prompts/PROJECT_RULES?level=PROJECT", body(rules("dev")), "web").statusCode()).isEqualTo(403)
        assertThat(call(dev, "DELETE", "/api/prompts/PROJECT_RULES?level=PROJECT", project = "web").statusCode()).isEqualTo(403)

        val byLead = call(lena, "PUT", "/api/prompts/PROJECT_RULES?level=PROJECT", body(rules("lena")), "web")
        assertThat(byLead.statusCode()).describedAs(byLead.body()).isEqualTo(200)
        val saved = byLead.json()
        assertThat(saved.path("canEdit").asBoolean()).isTrue()
        assertThat(saved.path("own").path("version").asInt()).isEqualTo(1)
        assertThat(saved.path("own").path("updatedBy").asText()).isEqualTo(lena)
        assertThat(saved.path("effective").path("source").asText()).isEqualTo("PROJECT")
        assertThat(saved.path("effective").path("body").asText()).isEqualTo(rules("lena"))
        assertThat(saved.path("differsFromBuiltin").asBoolean()).isTrue()

        val byManager = call(bea, "PUT", "/api/prompts/PROJECT_RULES?level=PROJECT", body(rules("bea")), "web")
        assertThat(byManager.statusCode()).describedAs(byManager.body()).isEqualTo(200)
        assertThat(
            byManager
                .json()
                .path("own")
                .path("version")
                .asInt(),
        ).isEqualTo(2)
        // Lena leads web only: api is not hers to open at all.
        assertThat(call(lena, "GET", "/api/prompts?level=PROJECT", project = "api").statusCode()).isEqualTo(403)
    }

    @Test
    fun `the organization's prompts are a manager's alone, and a project without its own follows them`() {
        assertThat(call(lena, "GET", "/api/prompts?level=ORG", project = "web").statusCode()).isEqualTo(403)
        assertThat(call(dev, "PUT", "/api/prompts/PROJECT_RULES?level=ORG", body(rules("dev")), "web").statusCode()).isEqualTo(403)
        assertThat(call(lena, "PUT", "/api/prompts/PROJECT_RULES?level=ORG", body(rules("lena")), "web").statusCode()).isEqualTo(403)

        val saved = call(bea, "PUT", "/api/prompts/PROJECT_RULES?level=ORG", body(rules("acme")))
        assertThat(saved.statusCode()).describedAs(saved.body()).isEqualTo(200)
        assertThat(
            saved
                .json()
                .path("effective")
                .path("source")
                .asText(),
        ).isEqualTo("ORG")
        assertThat(
            call(bea, "GET", "/api/prompts?level=ORG")
                .json()
                .first { it.path("key").asText() == "PROJECT_RULES" }
                .path("canEdit")
                .asBoolean(),
        ).isTrue()

        val onWeb = viewOf(call(lena, "GET", "/api/prompts?level=PROJECT", project = "web"), "PROJECT_RULES")
        assertThat(onWeb.path("effective").path("source").asText()).isEqualTo("ORG")
        assertThat(onWeb.path("effective").path("version").asInt()).isEqualTo(1)
        assertThat(onWeb.path("effective").path("updatedBy").asText()).isEqualTo(bea)
        assertThat(onWeb.path("own").isNull).isTrue()
        // A project with its own keeps it over the organization's.
        call(lena, "PUT", "/api/prompts/PROJECT_RULES?level=PROJECT", body(rules("web")), "web")
        assertThat(promptTemplateResolverService.forProject(web)[PromptKey.PROJECT_RULES].body).isEqualTo(rules("web"))
        assertThat(promptTemplateResolverService.forProject(fixture.acmeApi.projectId)[PromptKey.PROJECT_RULES].body).isEqualTo(rules("acme"))
    }

    @Test
    fun `a text that cannot be used is refused with every reason`() {
        val noContext = PromptTemplateCatalog.builtin(PromptKey.RESEARCH).replace("{{CONTEXT}}", "{{TICKET}}")

        val refused = call(lena, "PUT", "/api/prompts/RESEARCH?level=PROJECT", body(noContext), "web")

        assertThat(refused.statusCode()).isEqualTo(400)
        val answer = refused.json()
        assertThat(answer.path("code").asText()).isEqualTo("PROMPT_INVALID")
        assertThat(answer.path("message").asText()).isNotBlank()
        assertThat(answer.path("problems").map { it.asText() })
            .hasSize(2)
            .anyMatch { it.startsWith("Unknown placeholder {{TICKET}}") }
            .anyMatch { it.startsWith("{{CONTEXT}} is missing") }
        val empty = call(lena, "PUT", "/api/prompts/RESEARCH?level=PROJECT", body(" \n "), "web")
        assertThat(empty.json().path("problems").map { it.asText() }).containsExactly("The prompt is empty.")
        val long = call(lena, "PUT", "/api/prompts/PROJECT_RULES?level=PROJECT", body("x".repeat(40_001)), "web")
        assertThat(
            long
                .json()
                .path("problems")
                .single()
                .asText(),
        ).contains("at most 40000")
        assertThat(jdbc.queryForObject("SELECT count(*) FROM prompt_templates WHERE org_id = ?", Long::class.java, acme)).isZero()
    }

    @Test
    fun `a reset follows the level above and keeps the history, which a restore saves from`() {
        val first = PromptTemplateCatalog.builtin(PromptKey.REVIEW).replace("You are a Cruise Developer", "You are reviewer one")
        val second = PromptTemplateCatalog.builtin(PromptKey.REVIEW).replace("You are a Cruise Developer", "You are reviewer two")
        call(lena, "PUT", "/api/prompts/REVIEW?level=PROJECT", body(first), "web")
        call(lena, "PUT", "/api/prompts/REVIEW?level=PROJECT", body(second), "web")

        val reset = call(lena, "DELETE", "/api/prompts/REVIEW?level=PROJECT", project = "web")

        assertThat(reset.statusCode()).describedAs(reset.body()).isEqualTo(200)
        assertThat(reset.json().path("own").isNull).isTrue()
        assertThat(
            reset
                .json()
                .path("effective")
                .path("source")
                .asText(),
        ).isEqualTo("BUILTIN")
        val history = call(lena, "GET", "/api/prompts/REVIEW/history?level=PROJECT", project = "web").json()
        assertThat(history.map { it.path("version").asInt() }).containsExactly(3, 2, 1)
        assertThat(history[0].path("body").isNull).isTrue()
        assertThat(history[1].path("body").asText()).isEqualTo(second)
        assertThat(history.map { it.path("createdBy").asText() }.toSet()).containsExactly(lena)
        assertThat(call(lena, "DELETE", "/api/prompts/REVIEW?level=PROJECT", project = "web").statusCode())
            .describedAs("nothing of its own left to reset")
            .isEqualTo(404)

        val restored = call(lena, "PUT", "/api/prompts/REVIEW?level=PROJECT", body(history[2].path("body").asText()), "web").json()
        assertThat(restored.path("own").path("version").asInt()).isEqualTo(4)
        assertThat(restored.path("effective").path("body").asText()).isEqualTo(first)
        assertThat(call(dev, "GET", "/api/prompts/REVIEW/history?level=ORG", project = "web").statusCode()).isEqualTo(403)
    }

    /**
     * Two editors on one prompt: the second save, from the version both opened, would silently undo the first. With the
     * version it started from, it is refused; without one (an older page), it saves as before.
     */
    @Test
    fun `a save or reset from a version that is no longer the level's own is refused, and nothing is written`() {
        val path = "/api/prompts/PROJECT_RULES?level=PROJECT"

        fun save(
            text: String,
            base: String,
        ) = call(lena, "PUT", path, """{"body":${json.writeValueAsString(text)}$base}""", "web")

        assertThat(save(rules("one"), ""","baseVersion":null""").statusCode()).describedAs("no own text yet: from null").isEqualTo(200)
        val stale = save(rules("two"), ""","baseVersion":null""")
        assertThat(stale.statusCode()).isEqualTo(409)
        assertThat(stale.json().path("code").asText()).isEqualTo("PROMPT_CONFLICT")
        assertThat(stale.json().path("message").asText())
            .isEqualTo("Someone saved this prompt since you opened it — reload to see their version.")
        assertThat(save(rules("two"), ""","baseVersion":7""").statusCode()).isEqualTo(409)
        assertThat(
            save(rules("two"), ""","baseVersion":1""")
                .json()
                .path("own")
                .path("version")
                .asInt(),
        ).isEqualTo(2)
        assertThat(
            save(rules("three"), "")
                .json()
                .path("own")
                .path("version")
                .asInt(),
        ).describedAs("left out: not checked").isEqualTo(3)

        assertThat(call(lena, "DELETE", "$path&baseVersion=2", project = "web").statusCode()).isEqualTo(409)
        assertThat(call(lena, "DELETE", "$path&baseVersion=", project = "web").statusCode()).isEqualTo(409)
        val reset = call(lena, "DELETE", "$path&baseVersion=3", project = "web")
        assertThat(reset.statusCode()).describedAs(reset.body()).isEqualTo(200)
        // After a reset the level has no text of its own: the editor starts from null again.
        assertThat(save(rules("four"), ""","baseVersion":3""").statusCode()).isEqualTo(409)
        assertThat(
            save(rules("four"), ""","baseVersion":null""")
                .json()
                .path("own")
                .path("version")
                .asInt(),
        ).isEqualTo(5)
        assertThat(call(lena, "PUT", path, """{"body":"x","baseVersion":"two"}""", "web").statusCode()).isEqualTo(400)

        val versions = call(lena, "GET", "/api/prompts/PROJECT_RULES/history?level=PROJECT", project = "web").json()
        assertThat(versions.map { it.path("version").asInt() }).containsExactly(5, 4, 3, 2, 1)
        val refusals =
            jdbc.queryForObject(
                "SELECT count(*) FROM audit_logs WHERE org_id = ? AND module = 'prompts' AND outcome = 'FAILURE'",
                Long::class.java,
                acme,
            )
        // The five refused saves and resets; the unreadable baseVersion never reached the audited write.
        assertThat(refusals).isEqualTo(5)
    }

    @Test
    fun `each organization and each project reads only its own`() {
        call(bea, "PUT", "/api/prompts/PROJECT_RULES?level=ORG", body(rules("acme")))
        call(lena, "PUT", "/api/prompts/PLAN?level=PROJECT", body(PromptTemplateCatalog.builtin(PromptKey.PLAN) + "\nAcme's plan."), "web")

        val globex = call(dan, "GET", "/api/prompts?level=ORG").json()
        assertThat(globex.map { it.path("effective").path("source").asText() }.toSet()).containsExactly("BUILTIN")
        val globexWeb = call(dan, "GET", "/api/prompts?level=PROJECT", project = "web").json()
        assertThat(globexWeb.map { it.path("effective").path("source").asText() }.toSet()).containsExactly("BUILTIN")
        assertThat(call(dan, "GET", "/api/prompts/PLAN/history?level=PROJECT", project = "web").json()).isEmpty()
        val acmeApi = call(bea, "GET", "/api/prompts?level=PROJECT", project = "api").json()
        assertThat(viewOf(acmeApi, "PLAN").path("effective").path("source").asText()).isEqualTo("BUILTIN")
        assertThat(viewOf(acmeApi, "PROJECT_RULES").path("effective").path("source").asText()).isEqualTo("ORG")
        assertThat(
            promptTemplateResolverService.forProject(fixture.globexWeb.projectId)[PromptKey.PROJECT_RULES].source,
        ).isEqualTo(PromptSource.BUILTIN)
    }

    @Test
    fun `every save and reset is in the organization's log, naming the project or the organization`() {
        call(lena, "PUT", "/api/prompts/PROJECT_RULES?level=PROJECT", body(rules("lena")), "web")
        call(lena, "DELETE", "/api/prompts/PROJECT_RULES?level=PROJECT", project = "web")
        call(bea, "PUT", "/api/prompts/PROJECT_RULES?level=ORG", body(rules("acme")))

        val rows =
            jdbc.queryForList(
                "SELECT username, action, org_id, target_entity, target_id, outcome FROM audit_logs WHERE org_id = ? AND module = 'prompts' " +
                    "ORDER BY timestamp",
                acme,
            )
        assertThat(rows.map { listOf(it["username"], it["action"], it["target_entity"], it["target_id"], it["outcome"]) })
            .containsExactly(
                listOf(lena, "prompt-template-save", "project", web.toString(), "SUCCESS"),
                listOf(lena, "prompt-template-reset", "project", web.toString(), "SUCCESS"),
                listOf(bea, "prompt-template-save", "organization", acme.toString(), "SUCCESS"),
            )
    }

    // ── Preview ─────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a preview renders the task's next prompt with an unsaved draft, and says what saving it would refuse`() {
        val task = task(fixture.acmeWeb, "ACM-7", DeliveryPhase.PLAN)
        val draft = PromptTemplateCatalog.builtin(PromptKey.RESEARCH).replace("You are an expert software engineer", "You are Acme's researcher")

        val preview = call(lena, "POST", "/api/prompts/RESEARCH/preview", """{"taskId":"$task","body":${json.writeValueAsString(draft)}}""", "web")

        assertThat(preview.statusCode()).describedAs(preview.body()).isEqualTo(200)
        val prompt = preview.json().path("prompt").asText()
        assertThat(prompt).contains("You are Acme's researcher", "RESEARCH phase for Jira issue ACM-7", "docs/ACM-7/research.md")
        assertThat(prompt).contains("PROJECT BUILD & TEST RULES (MANDATORY)").doesNotContain("REPOSITORY BUILD & TEST POLICY")
        assertThat(preview.json().path("problems")).isEmpty()
        assertThat(jdbc.queryForObject("SELECT count(*) FROM prompt_templates WHERE org_id = ?", Long::class.java, acme))
            .describedAs("a preview saves nothing")
            .isZero()

        val broken = call(lena, "POST", "/api/prompts/RESEARCH/preview", """{"taskId":"$task","body":"Research {{ISSUE_KEY}}."}""", "web").json()
        assertThat(broken.path("prompt").asText()).startsWith("Research ACM-7.")
        assertThat(broken.path("problems").map { it.asText() }).anyMatch { it.startsWith("{{CONTEXT}} is missing") }

        // The project rules are previewed on the phase the task is in.
        val rules =
            call(
                lena,
                "POST",
                "/api/prompts/PROJECT_RULES/preview",
                """{"taskId":"$task","body":${json.writeValueAsString(rules("draft"))}}""",
                "web",
            ).json()
        assertThat(rules.path("prompt").asText()).contains("PLAN phase for Jira issue ACM-7", rules("draft"))
        // Another project's task is not found.
        val other = task(fixture.globexWeb, "GLX-1", DeliveryPhase.PLAN)
        assertThat(call(lena, "POST", "/api/prompts/PLAN/preview", """{"taskId":"$other"}""", "web").statusCode()).isEqualTo(404)
    }

    // ── The prompts a task's runs were started with ─────────────────────────────────────────────────────────────────

    @Test
    fun `each run's prompt is kept with the templates it used, and only its task's project sees it`() {
        val task = task(fixture.acmeWeb, "ACM-8", DeliveryPhase.IMPLEMENT)
        val phase = run(task, ExecutionKind.PHASE, "IMPLEMENT", Instant.parse("2026-11-02T10:00:00Z"))
        val side = run(task, ExecutionKind.REVIEW_REWORK, "REVIEW", Instant.parse("2026-11-02T11:00:00Z"))
        TenantContext.run(fixture.acmeWeb) {
            sessionPrompts.record(
                phase,
                spec(
                    task,
                    "the phase prompt",
                    mapOf("IMPLEMENT" to TemplateUse(PromptSource.PROJECT, 2), "PROJECT_RULES" to TemplateUse(PromptSource.ORG, 1)),
                ),
            )
            sessionPrompts.record(side, spec(task, "the CI fix prompt", mapOf("PROJECT_RULES" to TemplateUse(PromptSource.BUILTIN, null))))
        }

        val one = call(dev, "GET", "/api/delivery/$task/prompts/${phase.id}", project = "web")
        assertThat(one.statusCode()).describedAs(one.body()).isEqualTo(200)
        assertThat(one.json().path("prompt").asText()).isEqualTo("the phase prompt")
        assertThat(one.json().path("kind").asText() to one.json().path("phase").asText()).isEqualTo("PHASE" to "IMPLEMENT")
        assertThat(one.json().path("repo").asText()).isEqualTo("core")
        assertThat(one.json().path("engine").asText()).isEqualTo(EngineId.CLAUDE.id)
        assertThat(
            one
                .json()
                .path("templates")
                .path("PROJECT_RULES")
                .path("source")
                .asText(),
        ).isEqualTo("ORG")
        assertThat(
            one
                .json()
                .path("templates")
                .path("IMPLEMENT")
                .path("version")
                .asInt(),
        ).isEqualTo(2)
        val ciFix = call(dev, "GET", "/api/delivery/$task/prompts/${side.id}", project = "web").json()
        assertThat(ciFix.path("prompt").asText()).isEqualTo("the CI fix prompt")
        assertThat(
            ciFix
                .path("templates")
                .path("PROJECT_RULES")
                .path("version")
                .isNull,
        ).isTrue()

        assertThat(call(dan, "GET", "/api/delivery/$task/prompts/${phase.id}", project = "web").statusCode()).isEqualTo(404)
        assertThat(call(dev, "GET", "/api/delivery/$task/prompts/${phase.id}", project = "api").statusCode()).isEqualTo(404)
        assertThat(call(dev, "GET", "/api/delivery/$task/prompts/${UUID.randomUUID()}", project = "web").statusCode()).isEqualTo(404)
        // A run that never started takes its prompt with it.
        TenantContext.run(fixture.acmeWeb) { executions.deleteById(side.id!!) }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM session_prompts WHERE execution_id = ?", Long::class.java, side.id)).isZero()
    }

    private fun task(
        tenant: Tenant,
        issueKey: String,
        phase: DeliveryPhase,
    ): UUID {
        val id =
            TenantContext.run(tenant) {
                tasks
                    .save(
                        DeliveryTask(issueKey = issueKey, summary = "Refunds", phases = "RESEARCH,DESIGN,PLAN,IMPLEMENT,REVIEW", phase = phase),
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

    private fun run(
        task: UUID,
        kind: ExecutionKind,
        phaseKey: String,
        startedAt: Instant,
    ): PhaseExecution =
        TenantContext.run(fixture.acmeWeb) {
            executions.save(
                PhaseExecution(
                    taskId = task,
                    kind = kind,
                    issueKey = "ACM-8",
                    repo = "core",
                    phaseKey = phaseKey,
                    state = ExecutionState.COMPLETED,
                    engineId = EngineId.CLAUDE.id,
                    startedAt = startedAt,
                ),
            )
        }

    private fun spec(
        task: UUID,
        prompt: String,
        templates: Map<String, TemplateUse>,
    ) = ExecutionSpec(
        kind = ExecutionKind.PHASE,
        taskId = task,
        issueKey = "ACM-8",
        phaseKey = "IMPLEMENT",
        prompt = prompt,
        workingDir = null,
        promptTemplates = templates,
    )

    private fun rules(who: String) = "RULES OF $who\nRun the linter before every commit."

    private fun body(text: String) = """{"body":${json.writeValueAsString(text)}}"""

    private fun viewOf(
        response: HttpResponse<String>,
        key: String,
    ): JsonNode = viewOf(response.json(), key)

    private fun viewOf(
        views: JsonNode,
        key: String,
    ): JsonNode = views.first { it.path("key").asText() == key }

    private fun user(email: String): User =
        users.save(
            User(
                email = email,
                firstName = "Prompts",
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
        project: String? = null,
    ): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Authorization", "Bearer ${tokens.accessTokenOf(email, users)}")
                .header("Content-Type", "application/json")
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        project?.let { request.header("X-Cruise-Project", it) }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.json(): JsonNode = json.readTree(body())
}
