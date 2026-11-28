package com.synder.cruise.delivery.snapshot

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.prompts.PromptKey
import com.synder.cruise.delivery.prompts.PromptSource
import com.synder.cruise.delivery.prompts.PromptTemplateCatalog
import com.synder.cruise.delivery.prompts.TemplateUse
import com.synder.cruise.delivery.prompts.service.PromptTemplateResolverService
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.snapshot.service.TaskSettingsSnapshotsService
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.UUID
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

/**
 * A task keeps the prompt templates its snapshot version recorded: a project's or the organization's at
 * that version, whatever was saved since; a built-in one at today's text; and a kept version that is gone or no longer
 * usable gives way to the project's now. A task with no snapshot — or whose kept templates are the project's now — reads
 * exactly what a project's sessions read. On Acme's web from [TenancyFixture]; shares SettingsLevelsIntegrationTest's
 * application context.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class KeptPromptsIntegrationTest {
    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var taskSettingsSnapshotsService: TaskSettingsSnapshotsService

    @Autowired lateinit var promptTemplateResolverService: PromptTemplateResolverService

    @Autowired lateinit var dataSource: DataSource

    private lateinit var fixture: TenancyFixture
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val web get() = fixture.acmeWeb
    private val acme get() = fixture.acme.id!!

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "kept-prompts")
    }

    @AfterEach
    fun tearDown() {
        fixture.close()
    }

    @Test
    fun `a project's and the organization's templates are kept at the version the task's snapshot recorded`() {
        template(web.projectId, PromptKey.IMPLEMENT, 4, implement("version 4"))
        template(null, PromptKey.PLAN, 2, plan("version 2"))
        val kept = task("KP-1")
        TenantContext.run(web) { taskSettingsSnapshotsService.ensure(kept, null) }
        template(web.projectId, PromptKey.IMPLEMENT, 5, implement("version 5"))
        template(null, PromptKey.PLAN, 3, plan("version 3"))
        val fresh = task("KP-2")

        val templates = TenantContext.run(web) { promptTemplateResolverService.forTask(kept) }

        assertThat(templates[PromptKey.IMPLEMENT].let { Triple(it.source, it.version, it.body) })
            .isEqualTo(Triple(PromptSource.PROJECT, 4, implement("version 4")))
        assertThat(templates[PromptKey.PLAN].let { Triple(it.source, it.version, it.body) })
            .isEqualTo(Triple(PromptSource.ORG, 2, plan("version 2")))
        // What the run records beside its prompt: the templates it was rendered with.
        assertThat(templates.uses(listOf(PromptKey.IMPLEMENT, PromptKey.PLAN)))
            .isEqualTo(mapOf("IMPLEMENT" to TemplateUse(PromptSource.PROJECT, 4), "PLAN" to TemplateUse(PromptSource.ORG, 2)))
        val now = TenantContext.run(web) { promptTemplateResolverService.forTask(fresh) }
        assertThat(now[PromptKey.IMPLEMENT].version).describedAs("a task that starts afterwards reads the newer one").isEqualTo(5)
        assertThat(now[PromptKey.PLAN].version).isEqualTo(3)
    }

    /** A built-in text ships with the release: only its hash is recorded, and the task reads today's text. */
    @Test
    fun `a built-in template is kept as built-in - today's text, even when the project saved one since`() {
        val task = task("KP-3")
        TenantContext.run(web) { taskSettingsSnapshotsService.ensure(task, null) }
        template(web.projectId, PromptKey.RESEARCH, 1, PromptTemplateCatalog.builtin(PromptKey.RESEARCH) + "\nAsk Acme first.")

        val research = TenantContext.run(web) { promptTemplateResolverService.forTask(task) }[PromptKey.RESEARCH]

        assertThat(research.source).isEqualTo(PromptSource.BUILTIN)
        assertThat(research.version).isNull()
        assertThat(research.body).isEqualTo(PromptTemplateCatalog.builtin(PromptKey.RESEARCH))
    }

    @Test
    fun `a kept version that is gone, or no longer usable, gives way to the project's now`() {
        template(web.projectId, PromptKey.REVIEW, 3, "Review it.")
        template(web.projectId, PromptKey.REVIEW, 4, review("version 4"))
        val task = task("KP-4")
        snapshotWith(
            task,
            """{"IMPLEMENT":{"source":"PROJECT","version":9},"REVIEW":{"source":"PROJECT","version":3},"PLAN":{"source":"ORG","version":1}}""",
        )

        val templates = TenantContext.run(web) { promptTemplateResolverService.forTask(task) }
        val live = promptTemplateResolverService.forProject(web.projectId)

        assertThat(templates[PromptKey.IMPLEMENT]).describedAs("no such version").isEqualTo(live[PromptKey.IMPLEMENT])
        assertThat(templates[PromptKey.REVIEW].let { it.source to it.version })
            .describedAs("a text this release refuses")
            .isEqualTo(PromptSource.PROJECT to 4)
        assertThat(templates[PromptKey.PLAN]).describedAs("the organization never saved one").isEqualTo(live[PromptKey.PLAN])
        assertThat(templates[PromptKey.RESEARCH]).describedAs("a key the version does not hold").isEqualTo(live[PromptKey.RESEARCH])
    }

    /** Equivalence — a task that kept the project's templates, or keeps none, renders byte-identical prompts. */
    @Test
    fun `a task whose kept templates are the project's now, or that has no snapshot, reads exactly the project's`() {
        template(web.projectId, PromptKey.IMPLEMENT, 2, implement("version 2"))
        template(null, PromptKey.PROJECT_RULES, 1, "RULES OF ACME\nRun the linter before every commit.")
        val kept = task("KP-5")
        TenantContext.run(web) { taskSettingsSnapshotsService.ensure(kept, null) }
        val none = task("KP-6")
        val live = promptTemplateResolverService.forProject(web.projectId)

        PromptKey.entries.forEach { key ->
            assertThat(TenantContext.run(web) { promptTemplateResolverService.forTask(kept) }[key]).describedAs(key.name).isEqualTo(live[key])
            assertThat(TenantContext.run(web) { promptTemplateResolverService.forTask(none) }[key]).describedAs(key.name).isEqualTo(live[key])
        }
    }

    private fun task(issueKey: String): DeliveryTask =
        TenantContext.run(web) {
            tasks.save(DeliveryTask(issueKey = issueKey, summary = "Refunds", phases = "PLAN,IMPLEMENT,REVIEW", phase = DeliveryPhase.PLAN))
        }

    /** Version 1 of [task]'s snapshot, holding [prompts] as its templates. */
    private fun snapshotWith(
        task: DeliveryTask,
        prompts: String,
    ) {
        jdbc.update(
            "INSERT INTO task_settings (task_id, project_id, version, reason, setting_values, prompts) VALUES (?, ?, 1, 'START', '{}'::jsonb, ?::jsonb)",
            task.id,
            web.projectId,
            prompts,
        )
    }

    private fun template(
        projectId: UUID?,
        key: PromptKey,
        version: Int,
        body: String,
    ) {
        jdbc.update(
            "INSERT INTO prompt_templates (org_id, project_id, prompt_key, version, body) VALUES (?, ?, ?, ?, ?)",
            acme,
            projectId,
            key.name,
            version,
            body,
        )
    }

    private fun implement(note: String) = PromptTemplateCatalog.builtin(PromptKey.IMPLEMENT) + "\nKeep it small ($note)."

    private fun plan(note: String) = PromptTemplateCatalog.builtin(PromptKey.PLAN) + "\nName the risks ($note)."

    private fun review(note: String) = PromptTemplateCatalog.builtin(PromptKey.REVIEW) + "\nBe brief ($note)."
}
