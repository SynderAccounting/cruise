package com.synder.cruise.security

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.BugFixStatus
import com.synder.cruise.delivery.domain.DeliveryBugFix
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.repository.DeliveryBugFixRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.security.service.ProjectService
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.shared.exception.NotFoundException
import com.synder.cruise.sources.SourceSettingKeys
import com.synder.cruise.tenancy.Tenancy
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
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
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * An organization's projects: making one — its row, its directory name and directory, the settings it
 * starts with — renaming, archiving and restoring it. Acme (slug `acme-projects`) has web and api, Globex web; the
 * repositories' base is a temporary directory for the test.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class ProjectServiceIntegrationTest {
    @Autowired lateinit var projectService: ProjectService

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var settingsRows: SettingsRepository

    @Autowired lateinit var settings: DeliverySettingsResolver

    @Autowired lateinit var dataSource: DataSource

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var bugFixes: DeliveryBugFixRepository

    @Autowired lateinit var tenancy: Tenancy

    @Autowired lateinit var transactionManager: PlatformTransactionManager

    @TempDir lateinit var repos: File

    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private lateinit var fixture: TenancyFixture
    private var reposBasePath: String? = null

    private val acme get() = fixture.acme.id!!

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "projects")
        reposBasePath = basePath()
        pointTheRepositoriesAt(repos.absolutePath)
    }

    @AfterEach
    fun tearDown() {
        pointTheRepositoriesAt(reposBasePath)
        fixture.close()
    }

    @Test
    fun `a new project is its row, a directory name of its own and its directory under the repositories' base`() {
        val created = projectService.create(acme, "  QA Automation ", "qa-automation", createdBy = null)

        val row = projects.findById(created.project.id!!).orElseThrow()
        assertThat(row.orgId).isEqualTo(acme)
        assertThat(row.name).isEqualTo("QA Automation")
        assertThat(row.key).isEqualTo("qa-automation")
        assertThat(row.storageKey).isEqualTo("acme-projects-qa-automation")
        assertThat(row.archivedAt).isNull()
        assertThat(created.directoryProblem).isNull()
        assertThat(File(repos, ".projects/acme-projects-qa-automation")).isDirectory()
        assertThat(File(repos, ".projects/acme-projects-qa-automation/.home")).describedAs("its own home").isDirectory()
    }

    @Test
    fun `a new project starts with two settings rows of its own and reads its organization's connections`() {
        settingsRows.save(
            SettingsEntry(key = DeliverySettingKeys.GITHUB_ORG, value = "acme-gh", category = SettingsCategory.DELIVERY_SETTING, orgId = acme),
        )
        settings.evict()

        val project = projectService.create(acme, "Importer", "importer", createdBy = null).project

        val rows = jdbc.queryForList("SELECT key, value, org_id FROM settings WHERE project_id = ?", project.id)
        assertThat(rows.associate { it["key"] to it["value"] }).isEqualTo(
            mapOf(
                SourceSettingKeys.PHASES to """{"read":"off","waitSeconds":300}""",
                DeliverySettingKeys.JIRA_SYNC_ENABLED to "false",
            ),
        )
        assertThat(rows.map { it["org_id"] }).containsOnly(acme)
        asProject(project) {
            assertThat(settings.getBoolean(DeliverySettingKeys.JIRA_SYNC_ENABLED, true)).isFalse()
            assertThat(settings.getString(DeliverySettingKeys.GITHUB_ORG, "acme-org")).isEqualTo("acme-gh")
        }
    }

    @Test
    fun `a key that breaks the rules or is spelled like an id is refused, and nothing is written`() {
        for (key in listOf("QA", "qa_automation", "-qa", "", "3f2a6b1c-0d4e-4f5a-8b6c-7d8e9f0a1b2c")) {
            assertThatThrownBy { projectService.create(acme, "Refused", key, createdBy = null) }
                .describedAs(key)
                .isInstanceOf(IllegalArgumentException::class.java)
        }
        assertThatThrownBy { projectService.create(acme, " ", "blank-name", createdBy = null) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { projectService.create(acme, "n".repeat(201), "long-name", createdBy = null) }
            .isInstanceOf(IllegalArgumentException::class.java)

        assertThat(projects.findByOrgIdAndArchivedAtIsNullOrderByCreatedAtAsc(acme).map { it.key }).containsExactly("web", "api")
    }

    @Test
    fun `a key a project of the organization has is refused, an archived one's too, while another organization may have it`() {
        projects.save(projects.findById(fixture.acmeApi.projectId!!).orElseThrow().apply { archivedAt = Instant.now() })

        assertThatThrownBy { projectService.create(acme, "Web again", "web", createdBy = null) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("'web'")
        assertThatThrownBy { projectService.create(acme, "API again", "api", createdBy = null) }.isInstanceOf(IllegalStateException::class.java)

        val globexApi = projectService.create(fixture.globex.id!!, "API", "api", createdBy = null).project
        assertThat(globexApi.storageKey).isEqualTo("globex-projects-api")
    }

    /** The project cap, seeded 5: archiving frees no place. Acme has web and api. */
    @Test
    fun `a sixth project is refused, an archived one counted, and another organization is not held to Acme's count`() {
        listOf("one", "two", "three").forEach { projectService.create(acme, it.replaceFirstChar(Char::uppercase), it, createdBy = null) }
        archive(fixture.acmeApi.projectId!!)

        assertThatThrownBy { projectService.create(acme, "Six", "six", createdBy = null) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage("Acme has 5 projects, the most an organization may have — ask the Cruise team for more.")
        assertThat(projects.existsByOrgIdAndKey(acme, "six")).isFalse()
        assertThat(projectService.create(fixture.globex.id!!, "Six", "six", createdBy = null).project.key).isEqualTo("six")
    }

    /** The organization's row is locked before its projects are counted: two creates at four take turns, and one is refused. */
    @Test
    fun `two projects made at the same moment at four make one, and refuse the other`() {
        listOf("one", "two").forEach { projectService.create(acme, it.replaceFirstChar(Char::uppercase), it, createdBy = null) }
        val bothReady = CyclicBarrier(2)
        // Two threads of its own: the common pool has one thread on a two-core CI runner, where the barrier never trips.
        val pool = Executors.newFixedThreadPool(2)
        val outcomes =
            try {
                listOf("five", "fifth")
                    .map { key ->
                        CompletableFuture.supplyAsync({
                            bothReady.await(10, TimeUnit.SECONDS)
                            runCatching { projectService.create(acme, key, key, createdBy = null) }
                        }, pool)
                    }.map { it.get(30, TimeUnit.SECONDS) }
            } finally {
                pool.shutdownNow()
            }

        assertThat(outcomes.count { it.isSuccess }).isEqualTo(1)
        assertThat(outcomes.single { it.isFailure }.exceptionOrNull())
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage("Acme has 5 projects, the most an organization may have — ask the Cruise team for more.")
        assertThat(projects.countByOrgId(acme)).isEqualTo(5)
    }

    @Test
    fun `a directory that cannot be made is said, and the project is made all the same`() {
        val notADirectory = File(repos, "a-file").apply { writeText("not a directory") }
        pointTheRepositoriesAt(notADirectory.absolutePath)

        val created = projectService.create(acme, "Docs", "docs", createdBy = null)

        assertThat(created.directoryProblem).isEqualTo("Directory not created: .projects/acme-projects-docs")
        assertThat(projects.existsByOrgIdAndKey(acme, "docs")).isTrue()
    }

    @Test
    fun `archiving keeps the organization's last project, and a restored project is live again`() {
        val web = fixture.acmeWeb.projectId!!
        val api = fixture.acmeApi.projectId!!

        val archived = archive(web)

        assertThat(archived.archivedAt).isNotNull()
        assertThat(projects.findById(web).orElseThrow().archivedAt).isNotNull()
        assertThatThrownBy { archive(api) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage("API is the last project of Acme: an organization keeps one at least")

        val restored = projectService.restore(acme, web)

        assertThat(restored.archivedAt).isNull()
        assertThat(restored.archivedBy).isNull()
        assertThat(projects.findByOrgIdAndArchivedAtIsNullOrderByCreatedAtAsc(acme).map { it.key }).containsExactly("web", "api")
    }

    @Test
    fun `an archived project is out of every live listing, and work as it has no tenant`() {
        val web = fixture.acmeWeb.projectId!!

        archive(web)

        assertThat(projects.findLive(OrganizationStatus.ACTIVE).map { it.id }).doesNotContain(web)
        assertThat(tenancy.tenantOf(web)).describedAs("its agents' tokens are refused").isNull()

        projectService.restore(acme, web)

        assertThat(projects.findLive(OrganizationStatus.ACTIVE).map { it.id }).contains(web)
        assertThat(tenancy.tenantOf(web)).isEqualTo(fixture.acmeWeb)
    }

    @Test
    fun `a project with a phase running or being prepared, or a bug fix running, is not archived`() {
        val web = fixture.acmeWeb.projectId!!
        val task =
            TenantContext.run(fixture.acmeWeb) {
                tasks.save(
                    DeliveryTask(issueKey = "PRJ-1").apply {
                        phaseStatus = PhaseStatus.RUNNING
                        startRequestedAt = Instant.now()
                    },
                )
            }

        assertThatThrownBy { archive(web) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage("Stop the running session of Web first")

        TenantContext.run(fixture.acmeWeb) {
            bugFixes.save(DeliveryBugFix(taskId = task.id!!, bugKey = "PRJ-2", bugSummary = "x", status = BugFixStatus.RUNNING))
        }
        assertThatThrownBy { archive(web) }.hasMessage("Stop the 2 running sessions of Web first")
        assertThat(projects.findById(web).orElseThrow().archivedAt).isNull()
    }

    /**
     * The rename's session read the project before the archive committed, so it still holds the live project: written back
     * whole, it would undo the archive. It writes the name it changed, and the project stays archived.
     */
    @Test
    fun `a rename that read the project before it was archived leaves it archived`() {
        val web = fixture.acmeWeb.projectId!!

        TransactionTemplate(transactionManager).executeWithoutResult {
            assertThat(projects.findById(web).orElseThrow().archivedAt).isNull()
            // On a thread of its own, as another request's: never the common pool, whose one thread a CI runner may be using.
            val other = Executors.newSingleThreadExecutor()
            try {
                other.submit<Project> { archive(web) }.get(30, TimeUnit.SECONDS)
            } finally {
                other.shutdownNow()
            }
            projectService.rename(acme, web, "Web renamed")
        }

        val row = projects.findById(web).orElseThrow()
        assertThat(row.name).isEqualTo("Web renamed")
        assertThat(row.archivedAt).isNotNull()
    }

    @Test
    fun `renaming changes the name only, and another organization's project is not found`() {
        val renamed = projectService.rename(acme, fixture.acmeApi.projectId!!, " Public API ")

        assertThat(renamed.name).isEqualTo("Public API")
        assertThat(renamed.key).isEqualTo("api")
        val globexWeb = fixture.globexWeb.projectId!!
        assertThatThrownBy { projectService.rename(acme, globexWeb, "Mine") }.isInstanceOf(NotFoundException::class.java)
        assertThatThrownBy { archive(globexWeb) }.isInstanceOf(NotFoundException::class.java)
        assertThatThrownBy { projectService.restore(acme, globexWeb) }.isInstanceOf(NotFoundException::class.java)
        assertThatThrownBy { projectService.rename(acme, fixture.acmeApi.projectId!!, " ") }.isInstanceOf(IllegalArgumentException::class.java)
    }

    private fun <T> asProject(
        project: Project,
        block: () -> T,
    ): T = TenantContext.run(Tenant(project.orgId, project.id, project.storageKey), block)

    private fun basePath(): String? =
        jdbc.queryForObject(
            "SELECT value FROM settings WHERE key = ? AND org_id IS NULL",
            String::class.java,
            DeliverySettingKeys.REPOS_BASE_PATH,
        )

    /** Acme's project [projectId] archived as a manager's request archives it: running in a project of theirs, never with no tenant. */
    private fun archive(projectId: UUID): Project = TenantContext.run(fixture.acmeWeb) { projectService.archive(acme, projectId, by = null) }

    private fun pointTheRepositoriesAt(path: String?) {
        jdbc.update("UPDATE settings SET value = ? WHERE key = ? AND org_id IS NULL", path, DeliverySettingKeys.REPOS_BASE_PATH)
        settings.evict()
    }
}
