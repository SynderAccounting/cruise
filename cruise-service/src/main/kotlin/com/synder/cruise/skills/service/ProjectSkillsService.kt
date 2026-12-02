package com.synder.cruise.skills.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.engine.EngineSelector
import com.synder.cruise.security.Caller
import com.synder.cruise.skills.domain.MappedSkill
import com.synder.cruise.skills.domain.PhaseList
import com.synder.cruise.skills.domain.PhaseSkillMapping
import com.synder.cruise.skills.domain.SkillMode
import com.synder.cruise.skills.domain.SkillStatus
import com.synder.cruise.skills.dto.AvailableSkillResponse
import com.synder.cruise.skills.dto.PhaseSkillResponse
import com.synder.cruise.skills.dto.ProjectSkillsRequest
import com.synder.cruise.skills.dto.ProjectSkillsResponse
import com.synder.cruise.skills.repository.ProjectPhaseSkillRepository
import com.synder.cruise.skills.repository.SkillCollectionProjectRepository
import com.synder.cruise.skills.repository.SkillCollectionRepository
import com.synder.cruise.skills.repository.SkillRepository
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.util.UUID
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * A project's Phases & skills: which of its organization's skills each phase a session runs offers or requires, for the
 * request's project — the tenant names it, never the client. A save replaces the whole mapping. A skill must be installed to
 * be given to a phase — READY, its collection's files on the server — and of a collection that is for the project; one that
 * stopped being installed after it was given may stay where it is, so the rest can still be saved — no session gets it
 * while it is not. The project's sessions find their skills by name in one folder, so its phases may not be given two
 * skills of one name, whichever collections hold them.
 */
@Service
class ProjectSkillsService(
    private val mappings: ProjectPhaseSkillRepository,
    private val skills: SkillRepository,
    private val collections: SkillCollectionRepository,
    private val access: SkillCollectionProjectRepository,
    private val directories: SkillDirectories,
    private val settings: DeliverySettingsResolver,
    private val engines: EngineSelector,
    transactionManager: PlatformTransactionManager,
) {
    private val transaction = TransactionTemplate(transactionManager)

    /** The open project's mapping, the organization's skills to choose from, and what the project's phases run on and with. */
    fun view(canEdit: Boolean): ProjectSkillsResponse {
        val tenant = project()
        val projectId = requireNotNull(tenant.projectId)
        val usable = access.usableBy(tenant.orgId, projectId)
        val sources = collections.findByOrgIdOrderByInstalledAtAsc(tenant.orgId).filter { it.id in usable }.associateBy { it.id }
        val missing = missing(tenant.orgId, sources.keys)
        val mapped =
            mappings.findMapped(projectId).map {
                if (it.collectionId in missing || it.collectionId !in usable) it.copy(status = SkillStatus.FAILED) else it
            }
        // Only the skills of the collections the project may use are read, however many the organization holds.
        val usableSkills = if (usable.isEmpty()) emptyList() else skills.findByCollectionIdIn(usable)
        val available =
            usableSkills.sortedBy { it.name.lowercase() }.map { skill ->
                val collection = sources[skill.collectionId]
                AvailableSkillResponse(
                    skillId = skill.id.toString(),
                    name = skill.name,
                    collection = collection?.name.orEmpty(),
                    description = skill.description,
                    status = if (skill.collectionId in missing) SkillStatus.FAILED else skill.status,
                    needsTests = skill.needsTests,
                    suggestedPhases = PhaseList.of(skill.suggestedPhases),
                )
            }
        return ProjectSkillsResponse(
            phases = SkillPhases.SESSION.associateWith { phase -> mapped.filter { it.phase == phase }.map(::responseOf) },
            available = available,
            runTests = settings.getBoolean(DeliverySettingKeys.RUN_TESTS_IN_SESSIONS, true),
            engines = SkillPhases.SESSION.associateWith { engines.resolveLive(it.name).engine.id },
            rootProject = tenant.storageKey.isEmpty(),
            canEdit = canEdit,
        )
    }

    /**
     * Replaces the open project's mapping with [request]'s — a phase with no list, or a null in one, gives it nothing — and
     * answers the rows written. Throws [SkillRefusal] saying what is wrong with it.
     */
    fun replace(request: ProjectSkillsRequest): List<PhaseSkillMapping> {
        Caller.refuseDemo()
        val tenant = project()
        val projectId = requireNotNull(tenant.projectId)
        val requested = request.phases.orEmpty().mapValues { (_, entries) -> entries.orEmpty().filterNotNull() }
        val ids = requested.values.flatten().mapNotNull { entry -> entry.skillId?.let { runCatching { UUID.fromString(it) }.getOrNull() } }
        // Only the skills the mapping names are read, however many the organization holds.
        val known = skills.findAllById(ids.toSet()).filter { it.orgId == tenant.orgId }.associateBy { requireNotNull(it.id) }
        val missing = missing(tenant.orgId, known.values.map { it.collectionId }.toSet())
        val usable = access.usableBy(tenant.orgId, projectId)
        val names = collections.findByOrgIdOrderByInstalledAtAsc(tenant.orgId).associate { it.id to it.name }
        val current = mappings.findMapped(projectId).map { it.phase to it.skillId }.toSet()
        val rows =
            requested.flatMap { (key, entries) ->
                val phase =
                    SkillPhases.SESSION.firstOrNull { it.name == key }
                        ?: throw SkillRefusal.badMapping(
                            "$key is not a phase a session runs: skills go to Research, Design, Plan, Implement and Review",
                        )
                val seen = mutableSetOf<UUID>()
                entries.map { entry ->
                    val id =
                        entry.skillId?.let { runCatching { UUID.fromString(it) }.getOrNull() }
                            ?: throw SkillRefusal.badMapping("\"${entry.skillId.orEmpty().take(SHOWN)}\" is not a skill's id")
                    val skill = known[id] ?: throw SkillRefusal.unknownSkill(id)
                    if (!seen.add(id)) throw SkillRefusal.badMapping("${skill.name} is given to ${SkillPhases.titleOf(phase)} twice")
                    if ((phase to id) !in current) {
                        if (skill.collectionId !in usable) throw SkillRefusal.notForProject(skill.name, names[skill.collectionId].orEmpty())
                        if (skill.status != SkillStatus.READY || skill.collectionId in missing) throw SkillRefusal.skillNotReady(skill.name)
                    }
                    PhaseSkillMapping(phase, id, modeOf(entry.mode))
                }
            }
        rows
            .map { it.skillId }
            .distinct()
            .map { known.getValue(it) }
            .groupBy { it.name.lowercase() }
            .values
            .firstOrNull { it.size > 1 }
            ?.let { (first, second) ->
                throw SkillRefusal.badMapping(
                    "${first.name} of ${names[first.collectionId]} and ${second.name} of ${names[second.collectionId]} have one name, and a " +
                        "project's sessions find a skill by its name: give its phases one of them",
                )
            }
        try {
            transaction.executeWithoutResult { mappings.replace(tenant.orgId, projectId, rows) }
        } catch (e: DataIntegrityViolationException) {
            // A skill given here was removed by an update of its collection after it was read.
            throw SkillRefusal.skillsChanged().apply { initCause(e) }
        }
        return rows
    }

    /** Of [collectionIds], those whose files are not on the server: their skills count as not installed, whatever their rows say. */
    private fun missing(
        orgId: UUID,
        collectionIds: Set<UUID>,
    ): Set<UUID> = collectionIds.filterNot { directories.inPlace(orgId, it) }.toSet()

    private fun modeOf(mode: String?): SkillMode =
        when (mode?.trim()?.uppercase()) {
            null, "", SkillMode.OFFER.name -> SkillMode.OFFER
            SkillMode.REQUIRE.name -> SkillMode.REQUIRE
            else -> throw SkillRefusal.badMapping("${mode.orEmpty().take(SHOWN)} is no mode: a phase offers a skill (OFFER) or requires it (REQUIRE)")
        }

    private fun responseOf(skill: MappedSkill) =
        PhaseSkillResponse(
            skillId = skill.skillId.toString(),
            name = skill.name,
            collection = skill.collection,
            description = skill.description,
            mode = skill.mode,
            status = skill.status,
            needsTests = skill.needsTests,
            hasScripts = skill.hasScripts,
        )

    private fun project(): Tenant =
        TenantContext.get()?.takeUnless { it.isPlatform }?.takeIf { it.projectId != null } ?: throw SkillRefusal.noProject()

    private companion object {
        /** How much of a refused value a refusal repeats. */
        const val SHOWN = 60
    }
}
