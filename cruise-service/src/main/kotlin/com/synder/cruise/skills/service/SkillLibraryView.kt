package com.synder.cruise.skills.service

import com.synder.cruise.skills.domain.PhaseList
import com.synder.cruise.skills.domain.Skill
import com.synder.cruise.skills.domain.SkillCollection
import com.synder.cruise.skills.domain.SkillProject
import com.synder.cruise.skills.domain.SkillSourceType
import com.synder.cruise.skills.domain.SkillStatus
import com.synder.cruise.skills.domain.SkillUse
import com.synder.cruise.skills.dto.SkillCollectionResponse
import com.synder.cruise.skills.dto.SkillProjectResponse
import com.synder.cruise.skills.dto.SkillResponse
import com.synder.cruise.skills.dto.SkillUseResponse
import com.synder.cruise.skills.repository.ProjectPhaseSkillRepository
import com.synder.cruise.skills.repository.SkillCollectionProjectRepository
import com.synder.cruise.skills.repository.SkillCollectionRepository
import com.synder.cruise.skills.repository.SkillRepository
import java.nio.file.Path
import java.util.UUID
import org.springframework.stereotype.Component

/**
 * The organization's skills as its Skills page shows them: each collection with its skills by name, each skill with its
 * managers' marks and the phases of the organization's projects that use it. A collection whose files are not where its row
 * says is shown FAILED, with what to do, whatever its row says.
 */
@Component
class SkillLibraryView(
    private val collections: SkillCollectionRepository,
    private val skills: SkillRepository,
    private val mappings: ProjectPhaseSkillRepository,
    private val access: SkillCollectionProjectRepository,
    private val directories: SkillDirectories,
) {
    /** Every collection of [orgId], in the order they were installed. */
    fun collections(orgId: UUID): List<SkillCollectionResponse> {
        val all = collections.findByOrgIdOrderByInstalledAtAsc(orgId)
        if (all.isEmpty()) return emptyList()
        val rows = skills.findByOrgId(orgId).groupBy { it.collectionId }
        val uses = mappings.usesIn(orgId).groupBy { it.skillId }
        val listed = access.listed(orgId)
        val library = directories.library(orgId).toPath()
        return all.map { responseOf(it, rows[it.id].orEmpty(), uses, listed[it.id].orEmpty(), library) }
    }

    /** Collection [id] of [orgId]. */
    fun collection(
        orgId: UUID,
        id: UUID,
    ): SkillCollectionResponse {
        val collection = collections.findByIdAndOrgId(id, orgId) ?: throw SkillRefusal.notFound(id)
        val uses = mappings.usesIn(orgId).groupBy { it.skillId }
        val listed = access.listed(orgId)[id].orEmpty()
        return responseOf(collection, skills.findByCollectionId(id), uses, listed, directories.library(orgId).toPath())
    }

    private fun responseOf(
        collection: SkillCollection,
        rows: List<Skill>,
        uses: Map<UUID, List<SkillUse>>,
        listed: List<SkillProject>,
        library: Path,
    ): SkillCollectionResponse {
        val missing = collection.status == SkillStatus.READY && !CollectionFiles.inPlace(library, collection.id)
        return SkillCollectionResponse(
            id = collection.id.toString(),
            name = collection.name,
            sourceType = collection.sourceType,
            sourceUrl = collection.sourceUrl,
            sourceRef = collection.sourceRef,
            needsSetup = collection.needsSetup,
            status = if (missing) SkillStatus.FAILED else collection.status,
            error = if (missing) missingFiles(collection.sourceType) else collection.error,
            installedBy = collection.installedBy,
            installedAt = collection.installedAt,
            updatedAt = collection.updatedAt,
            allProjects = collection.allProjects,
            projects = if (collection.allProjects) emptyList() else listed.map { SkillProjectResponse(it.id.toString(), it.name) },
            sizeBytes = collection.sizeBytes,
            skills = rows.sortedBy { it.name.lowercase() }.map { skillOf(it, uses[it.id].orEmpty()) },
            newestCommit = collection.newestCommit,
            checkedAt = collection.checkedAt,
            pluginName = collection.pluginName,
        )
    }

    private fun skillOf(
        skill: Skill,
        uses: List<SkillUse>,
    ) = SkillResponse(
        id = skill.id.toString(),
        name = skill.name,
        description = skill.description,
        path = skill.path,
        hasScripts = skill.hasScripts,
        needsTests = skill.needsTests,
        status = skill.status,
        error = skill.error,
        suggestedPhases = PhaseList.of(skill.suggestedPhases),
        phases = uses.map { SkillUseResponse(it.projectId.toString(), it.projectName, it.phase, it.mode) },
    )

    companion object {
        /** Why a collection whose files are not on the server is FAILED, and how it gets them back: from its source again. */
        fun missingFiles(sourceType: SkillSourceType): String =
            when (sourceType) {
                SkillSourceType.GITHUB, SkillSourceType.PLUGIN -> "Its files are missing from the server: update it to put them back"
                SkillSourceType.ARCHIVE -> "Its files are missing from the server: upload its archive again to put them back"
            }
    }
}
