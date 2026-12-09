package com.synder.cruise.skills

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.process.AgentRun
import com.synder.cruise.delivery.process.AgentRuns
import com.synder.cruise.skills.domain.PhaseSkillMapping
import com.synder.cruise.skills.domain.Skill
import com.synder.cruise.skills.domain.SkillCollection
import com.synder.cruise.skills.domain.SkillMode
import com.synder.cruise.skills.domain.SkillSourceType
import com.synder.cruise.skills.domain.SkillStatus
import com.synder.cruise.skills.repository.ProjectPhaseSkillRepository
import com.synder.cruise.skills.repository.SkillCollectionRepository
import com.synder.cruise.skills.repository.SkillRepository
import com.synder.cruise.skills.service.CollectionFiles
import com.synder.cruise.skills.service.SkillDirectories
import com.synder.cruise.skills.service.SkillLibraryLock
import com.synder.cruise.skills.service.SkillRemovalService
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.io.File
import java.nio.file.Files
import java.util.UUID
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

/**
 * A run of a project keeps the skills it started with until it ends — through a removal of a collection, an update of
 * another and a change of the project's mapping — while the next run gets what is there now; once the run is over, what
 * only it kept goes. The runs are opened as every launcher opens them ([AgentRuns]), for Acme's web, in a temporary
 * repositories' base. The application context is WebSocketTenancyIntegrationTest's — a real port — so no new one starts.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class SkillFilesInUseIntegrationTest {
    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var collections: SkillCollectionRepository

    @Autowired lateinit var skills: SkillRepository

    @Autowired lateinit var mappings: ProjectPhaseSkillRepository

    @Autowired lateinit var directories: SkillDirectories

    @Autowired lateinit var lock: SkillLibraryLock

    @Autowired lateinit var skillRemovalService: SkillRemovalService

    @Autowired lateinit var runs: AgentRuns

    @Autowired lateinit var settings: DeliverySettingsResolver

    @Autowired lateinit var dataSource: DataSource

    @TempDir lateinit var repos: File

    private lateinit var fixture: TenancyFixture
    private var reposBasePath: String? = null
    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private val acme get() = fixture.acme.id!!
    private val web get() = fixture.acmeWeb.projectId!!
    private val library get() = directories.library(acme)
    private val links get() = File(repos, ".projects/${fixture.acmeWeb.storageKey}/.claude-cli/skills")

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "skill-files")
        reposBasePath = jdbc.queryForObject("SELECT value FROM settings WHERE key = ? AND org_id IS NULL", String::class.java, REPOS)
        pointTheRepositoriesAt(repos.absolutePath)
    }

    @AfterEach
    fun tearDown() {
        pointTheRepositoriesAt(reposBasePath)
        fixture.close()
    }

    @Test
    fun `a run keeps its files and links through a skillRemovalService, an update and a mapping change, and they go once it ends`() {
        val gstack = collection("gstack")
        val (investigate, review) = skill(gstack, "investigate") to skill(gstack, "review")
        val first = place(gstack, mapOf("investigate" to "investigate", "review" to "review"))
        val notes = collection("notes")
        val releaseNotes = skill(notes, "release-notes")
        val notesRevision = place(notes, mapOf("release-notes" to "release notes"))
        map(
            PhaseSkillMapping(DeliveryPhase.RESEARCH, investigate.id!!, SkillMode.OFFER),
            PhaseSkillMapping(DeliveryPhase.REVIEW, review.id!!, SkillMode.REQUIRE),
            PhaseSkillMapping(DeliveryPhase.PLAN, releaseNotes.id!!, SkillMode.OFFER),
        )
        val started = open()
        assertThat(links.list()).containsExactlyInAnyOrder("investigate", "review", "release-notes")

        // Meanwhile: the project gives investigate to no phase, gstack is updated, and notes is removed.
        map(PhaseSkillMapping(DeliveryPhase.REVIEW, review.id!!, SkillMode.REQUIRE))
        val second = lock.locked(acme) { place(gstack, mapOf("review" to "review, updated")) }
        skillRemovalService.remove(acme, notes.id)

        assertThat(File(library, first)).describedAs("the revision the run started with").isDirectory()
        assertThat(File(library, notesRevision)).describedAs("a removed collection's files, in use").isDirectory()
        assertThat(File(links, "release-notes/SKILL.md").readText()).isEqualTo("release notes")
        val next = open()
        assertThat(links.list()).describedAs("the running run's links stay").containsExactlyInAnyOrder("investigate", "review", "release-notes")
        // What the running run's sandbox shows at gstack's link: the revision it opened with.
        assertThat(File(library, "$first/investigate/SKILL.md").readText()).isEqualTo("investigate")
        assertThat(File(links, "review/SKILL.md").readText()).describedAs("the next run reads the update").isEqualTo("review, updated")
        assertThat(collections.findById(notes.id)).describedAs("the removed collection's rows go at once").isEmpty()
        assertThat(mappings.findMapped(web).map { it.name }).containsExactly("review")

        started.close()

        assertThat(library.list()).describedAs("what only the ended run kept goes").containsExactlyInAnyOrder("${gstack.id}", second)
        next.close()
        open().close()
        assertThat(links.list()).describedAs("the next refresh takes the ended run's links away").containsExactly("review")
        assertThat(library.list()).containsExactlyInAnyOrder("${gstack.id}", second)
    }

    @Test
    fun `a collection no run uses is removed with its files at once, and an update leaves only the revision its link points at`() {
        val gstack = collection("gstack")
        skill(gstack, "review")
        place(gstack, mapOf("review" to "review"))
        val notes = collection("notes")
        place(notes, mapOf("release-notes" to "release notes"))

        val second = lock.locked(acme) { place(gstack, mapOf("review" to "review, updated")) }
        skillRemovalService.remove(acme, notes.id)

        assertThat(library.list()).containsExactlyInAnyOrder("${gstack.id}", second)
        assertThat(File(library, "${gstack.id}/review/SKILL.md").readText()).isEqualTo("review, updated")
        assertThat(directories.staging(acme).list().orEmpty()).describedAs("nothing swept is left").isEmpty()
    }

    /** A run of Acme's web, opened as every launcher opens one. */
    private fun open(): AgentRun = TenantContext.run(fixture.acmeWeb) { runs.open(mutableMapOf()) }

    private fun map(vararg phases: PhaseSkillMapping) = mappings.replace(acme, web, phases.toList())

    /** [collection]'s files swapped in, a folder with a SKILL.md for each of [texts], name to text; the revision's name. */
    private fun place(
        collection: SkillCollection,
        texts: Map<String, String>,
    ): String {
        val files =
            File(repos, "prepared-${UUID.randomUUID()}").apply {
                texts.forEach { (name, text) -> File(this, "$name/SKILL.md").apply { parentFile.mkdirs() }.writeText(text) }
            }
        val library = directories.library(collection.orgId).apply { mkdirs() }.toPath()
        CollectionFiles.swap(library, collection.id, files.toPath()) {}
        return Files.readSymbolicLink(library.resolve(collection.id.toString())).toString()
    }

    private fun collection(name: String): SkillCollection =
        collections.saveAndFlush(
            SkillCollection(
                id = UUID.randomUUID(),
                orgId = acme,
                name = name,
                sourceType = SkillSourceType.ARCHIVE,
                sourceUrl = "$name.zip",
                status = SkillStatus.READY,
                installedBy = "bea@acme.example",
            ),
        )

    private fun skill(
        collection: SkillCollection,
        name: String,
    ): Skill =
        skills.saveAndFlush(
            Skill(
                orgId = acme,
                collectionId = collection.id,
                name = name,
                description = "What $name does.",
                path = name,
                hasScripts = false,
                status = SkillStatus.READY,
            ),
        )

    private fun pointTheRepositoriesAt(path: String?) {
        jdbc.update("UPDATE settings SET value = ? WHERE key = ? AND org_id IS NULL", path, REPOS)
        settings.evict()
    }

    private companion object {
        const val REPOS = DeliverySettingKeys.REPOS_BASE_PATH
    }
}
