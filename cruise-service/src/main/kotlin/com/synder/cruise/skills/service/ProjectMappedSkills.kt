package com.synder.cruise.skills.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.skills.domain.MappedSkill
import com.synder.cruise.skills.domain.RunSkills
import com.synder.cruise.skills.domain.SkillStatus
import com.synder.cruise.skills.repository.ProjectPhaseSkillRepository
import com.synder.cruise.skills.repository.SkillCollectionProjectRepository
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.util.UUID
import org.springframework.stereotype.Component

/**
 * What a project's sessions get of the skills its phases are given (`project_phase_skills`), as they can use them: a skill
 * whose collection's files are not on the server, or whose collection is not for the project, counts as not installed,
 * whatever its row says, and so does a second skill of a name one of them has — the project's skill links are named by it;
 * one built around running tests is left out while the project's sessions run none ([MappedSkill.usable]). The root
 * project gets none: its Claude directory is the server's, which links to no organization's skills.
 *
 * A run reads it once ([forRun]) and hands that reading on, so its prompt, its log line, its links and its sandbox agree.
 */
@Component
class ProjectMappedSkills(
    private val mappings: ProjectPhaseSkillRepository,
    private val access: SkillCollectionProjectRepository,
    private val directories: SkillDirectories,
    private val settings: DeliverySettingsResolver,
) : MappedSkills {
    /** [tenant]'s mapping read once, for a run: none for the root project. */
    override fun forRun(tenant: Tenant): RunSkills = RunSkills(mapped(tenant), runTests())

    /** The open project's mapping read once, for a run; none with no project open. */
    fun forRun(): RunSkills = openProject()?.let(::forRun) ?: RunSkills.NONE

    /** Each skill [tenant]'s sessions can use, once, whatever phases have it: what the project's `skills/` links to. */
    fun of(tenant: Tenant): List<MappedSkill> = forRun(tenant).usable()

    /** The skills the open project gives [phase], whatever their state, which its prompt lists the usable ones of. */
    fun forPhase(phase: DeliveryPhase): List<MappedSkill> = forRun().forPhase(phase)

    /** The open project's phases given a skill its sessions can use. */
    fun phasesWithSkills(): Set<DeliveryPhase> = usableByPhase().keys

    /** The skills a session of each of the open project's phases can use, by phase; a phase given none is not there. */
    fun usableByPhase(): Map<DeliveryPhase, List<MappedSkill>> = forRun().usableByPhase()

    /**
     * What a task's log says [phase] runs with when its skills are on ([RunSkills.summaryFor]), read from [skills] — the run's
     * own reading, else the open project's now — or why there are none.
     */
    fun summaryFor(
        phase: DeliveryPhase,
        skipped: Set<UUID> = emptySet(),
        skills: RunSkills? = null,
    ): String {
        val tenant = openProject() ?: return "no project is open"
        if (tenant.storageKey.isEmpty()) return "the root project's sessions get none of the organization's skills"
        return (skills ?: forRun(tenant)).summaryFor(phase, skipped)
    }

    /**
     * [tenant]'s mapping, a skill marked FAILED whose collection's files are missing or whose collection is not for the
     * project, and so is a skill of a name an earlier usable one has; none for the root project.
     */
    private fun mapped(tenant: Tenant): List<MappedSkill> {
        val projectId = tenant.projectId?.takeIf { tenant.storageKey.isNotEmpty() } ?: return emptyList()
        val skills = mappings.findMapped(projectId)
        val usable = access.usableBy(tenant.orgId, projectId)
        val inPlace = skills.map { it.collectionId }.distinct().associateWith { it in usable && directories.inPlace(tenant.orgId, it) }
        val named = mutableMapOf<String, UUID>()
        return skills.map {
            val installed = inPlace[it.collectionId] == true && it.status == SkillStatus.READY
            if (installed && named.getOrPut(it.name.lowercase()) { it.skillId } == it.skillId) it else it.copy(status = SkillStatus.FAILED)
        }
    }

    private fun openProject(): Tenant? = TenantContext.get()?.takeUnless { it.isPlatform }?.takeIf { it.projectId != null }

    private fun runTests(): Boolean = settings.getBoolean(DeliverySettingKeys.RUN_TESTS_IN_SESSIONS, true)

    companion object {
        /** What a task's log says of a phase the project gives no skill. */
        const val NONE_GIVEN = RunSkills.NONE_GIVEN
    }
}
