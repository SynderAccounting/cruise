package com.synder.cruise.skills

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.skills.domain.PhaseSkillMapping
import com.synder.cruise.skills.domain.Skill
import com.synder.cruise.skills.domain.SkillCollection
import com.synder.cruise.skills.domain.SkillMode
import com.synder.cruise.skills.domain.SkillSourceType
import com.synder.cruise.skills.domain.SkillStatus
import com.synder.cruise.skills.repository.ProjectPhaseSkillRepository
import com.synder.cruise.skills.repository.SkillCollectionProjectRepository
import com.synder.cruise.skills.repository.SkillCollectionRepository
import com.synder.cruise.skills.repository.SkillRepository
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.UUID
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

/**
 * The tables of an organization's skills as the change log makes them: a collection's name once per organization in any
 * case, a skill's name in as many collections as hold it, a project's mapping once per phase and skill, the projects a
 * collection is for, and what a deleted collection, skill, project or organization takes with it. The context is
 * NobodyRequestIntegrationTest's, so no new one starts.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class SkillTablesIntegrationTest {
    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var collections: SkillCollectionRepository

    @Autowired lateinit var skills: SkillRepository

    @Autowired lateinit var mappings: ProjectPhaseSkillRepository

    @Autowired lateinit var access: SkillCollectionProjectRepository

    @Autowired lateinit var dataSource: DataSource

    private lateinit var fixture: TenancyFixture
    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private val acme get() = fixture.acme.id!!
    private val web get() = fixture.acmeWeb.projectId!!
    private val api get() = fixture.acmeApi.projectId!!

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "skill-tables")
    }

    @AfterEach
    fun tearDown() {
        fixture.close()
    }

    @Test
    fun `an organization names each collection once in any case, and another organization may use the name`() {
        collection(acme, "gstack")

        assertThatThrownBy { collection(acme, "GStack") }.isInstanceOf(DataIntegrityViolationException::class.java)
        collection(fixture.globex.id!!, "gstack")

        assertThat(collections.existsByOrgIdAndNameIgnoreCase(acme, "GSTACK")).isTrue()
        assertThat(collections.existsByOrgIdAndNameIgnoreCase(acme, "superpowers")).isFalse()
    }

    /** A project's choice of skills holds one of a name; the organization may hold one in each collection, as two versions of one. */
    @Test
    fun `two collections of an organization may each hold a skill of one name`() {
        val gstack = collection(acme, "gstack")
        val next = collection(acme, "gstack-next")
        skill(gstack, "investigate")

        val again = skill(next, "Investigate")
        skill(collection(fixture.globex.id!!, "gstack"), "investigate")

        assertThat(skills.findByCollectionId(next.id).map { it.id }).containsExactly(again.id)
    }

    @Test
    fun `a collection is for all projects unless it lists some, and a project or a collection deleted takes its rows`() {
        val gstack = collection(acme, "gstack")
        val own = collection(acme, "Your own")
        assertThat(access.usableBy(acme, web)).containsExactlyInAnyOrder(gstack.id, own.id)

        jdbc.update("UPDATE skill_collections SET all_projects = false WHERE id = ?", own.id)
        access.replace(own.id, setOf(api))

        assertThat(access.usableBy(acme, web)).containsExactly(gstack.id)
        assertThat(access.usableBy(acme, api)).containsExactlyInAnyOrder(gstack.id, own.id)
        assertThat(access.listed(acme).getValue(own.id).map { it.name }).containsExactly("API")
        projects.deleteById(api)
        assertThat(access.listed(acme)).isEmpty()
        access.replace(own.id, setOf(web))
        collections.deleteById(own.id)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM skill_collection_projects WHERE collection_id = ?", Int::class.java, own.id)).isZero()
    }

    @Test
    fun `a collection narrowed to some projects takes its skills from the phases of the others`() {
        val gstack = collection(acme, "gstack")
        val investigate = skill(gstack, "investigate")
        val notes = skill(collection(acme, "Your own"), "release-notes")
        mappings.replace(acme, web, listOf(PhaseSkillMapping(DeliveryPhase.RESEARCH, investigate.id!!, SkillMode.OFFER)))
        mappings.replace(
            acme,
            api,
            listOf(
                PhaseSkillMapping(DeliveryPhase.RESEARCH, investigate.id!!, SkillMode.OFFER),
                PhaseSkillMapping(DeliveryPhase.REVIEW, notes.id!!, SkillMode.OFFER),
            ),
        )

        mappings.dropUsesOutside(gstack.id, setOf(web))

        assertThat(mappings.findMapped(web).map { it.name }).containsExactly("investigate")
        assertThat(mappings.findMapped(api).map { it.name }).describedAs("another collection's stays").containsExactly("release-notes")
        mappings.dropUsesOutside(gstack.id, emptySet())
        assertThat(mappings.findMapped(web)).isEmpty()
    }

    @Test
    fun `a project maps a skill once per phase, in the five phases a session runs, offered or required`() {
        val investigate = skill(collection(acme, "gstack"), "investigate")
        mappings.replace(acme, web, listOf(PhaseSkillMapping(DeliveryPhase.RESEARCH, investigate.id!!, SkillMode.REQUIRE)))

        assertThatThrownBy { insertMapping(web, "RESEARCH", investigate.id!!, "OFFER") }.isInstanceOf(DataIntegrityViolationException::class.java)
        assertThatThrownBy { insertMapping(web, "TESTING", investigate.id!!, "OFFER") }.isInstanceOf(DataIntegrityViolationException::class.java)
        assertThatThrownBy { insertMapping(web, "PLAN", investigate.id!!, "MAYBE") }.isInstanceOf(DataIntegrityViolationException::class.java)
        insertMapping(web, "IMPLEMENT", investigate.id!!, "OFFER")

        val mapped = mappings.findMapped(web)
        assertThat(mapped.map { it.phase to it.mode }).containsExactly(
            DeliveryPhase.RESEARCH to SkillMode.REQUIRE,
            DeliveryPhase.IMPLEMENT to SkillMode.OFFER,
        )
        assertThat(mapped.first().collection).isEqualTo("gstack")
        assertThat(mappings.findMapped(api)).isEmpty()
    }

    @Test
    fun `a deleted collection takes its skills and their phases, and a deleted project its mapping`() {
        val gstack = collection(acme, "gstack")
        val investigate = skill(gstack, "investigate")
        val own = skill(collection(acme, "Your own"), "release-notes")
        mappings.replace(acme, web, listOf(PhaseSkillMapping(DeliveryPhase.RESEARCH, investigate.id!!, SkillMode.OFFER)))
        mappings.replace(acme, api, listOf(PhaseSkillMapping(DeliveryPhase.REVIEW, own.id!!, SkillMode.OFFER)))

        collections.deleteById(gstack.id)

        assertThat(skills.findById(investigate.id!!)).isEmpty()
        assertThat(mappings.findMapped(web)).isEmpty()
        assertThat(mappings.usesIn(acme).map { it.projectName to it.phase }).containsExactly("API" to DeliveryPhase.REVIEW)

        projects.deleteById(api)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM project_phase_skills WHERE org_id = ?", Int::class.java, acme)).isZero()
    }

    /** Every page of an organization's library and of its projects reads its skills by the organization. */
    @Test
    fun `an organization's skills are found by an index, and a skill is suggested no phase until it is marked`() {
        val indexed =
            jdbc.queryForObject(
                "SELECT indexdef FROM pg_indexes WHERE tablename = 'skills' AND indexname = 'ix_skills_org'",
                String::class.java,
            )

        assertThat(indexed).contains("(org_id)")
        val investigate = skill(collection(acme, "gstack"), "investigate")
        assertThat(jdbc.queryForObject("SELECT suggested_phases FROM skills WHERE id = ?", String::class.java, investigate.id)).isEmpty()
        val plugin =
            jdbc.update(
                "UPDATE skill_collections SET source_type = 'PLUGIN', plugin_name = 'review-kit' WHERE name = 'gstack' AND org_id = ?",
                acme,
            )
        assertThat(plugin).isEqualTo(1)
        assertThatThrownBy { jdbc.update("UPDATE skill_collections SET source_type = 'NPM' WHERE org_id = ?", acme) }
            .isInstanceOf(DataIntegrityViolationException::class.java)
    }

    @Test
    fun `a deleted organization takes its collections, skills and mappings`() {
        val investigate = skill(collection(acme, "gstack"), "investigate")
        mappings.replace(acme, web, listOf(PhaseSkillMapping(DeliveryPhase.PLAN, investigate.id!!, SkillMode.OFFER)))

        organizations.deleteById(acme)

        for (table in listOf("skill_collections", "skills", "project_phase_skills")) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM $table WHERE org_id = ?", Int::class.java, acme)).describedAs(table).isZero()
        }
    }

    private fun collection(
        orgId: UUID,
        name: String,
    ): SkillCollection =
        collections.saveAndFlush(
            SkillCollection(
                id = UUID.randomUUID(),
                orgId = orgId,
                name = name,
                sourceType = SkillSourceType.GITHUB,
                sourceUrl = "https://github.com/acme/$name",
                status = SkillStatus.READY,
                installedBy = "bea@acme.example",
            ),
        )

    private fun skill(
        collection: SkillCollection,
        name: String,
        status: SkillStatus = SkillStatus.READY,
    ): Skill =
        skills.saveAndFlush(
            Skill(
                orgId = collection.orgId,
                collectionId = collection.id,
                name = name,
                description = "What $name does.",
                path = name,
                hasScripts = false,
                status = status,
            ),
        )

    private fun insertMapping(
        projectId: UUID,
        phase: String,
        skillId: UUID,
        mode: String,
    ) = jdbc.update(
        "INSERT INTO project_phase_skills (org_id, project_id, phase, skill_id, mode) VALUES (?, ?, ?, ?, ?)",
        acme,
        projectId,
        phase,
        skillId,
        mode,
    )
}
