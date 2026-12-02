package com.synder.cruise.skills.service

import com.synder.cruise.security.Caller
import com.synder.cruise.skills.domain.PhaseList
import com.synder.cruise.skills.domain.Skill
import com.synder.cruise.skills.domain.SkillMark
import com.synder.cruise.skills.dto.LosingPhaseResponse
import com.synder.cruise.skills.dto.SkillUpdatePreviewResponse
import com.synder.cruise.skills.repository.ProjectPhaseSkillRepository
import com.synder.cruise.skills.repository.SkillCollectionRepository
import com.synder.cruise.skills.repository.SkillRepository
import java.util.UUID
import org.springframework.stereotype.Service

/**
 * What an update of a collection would bring, read as the update reads its source — a repository at its newest commit, or
 * the fixed archive uploaded for it — and changing nothing: the skills it would add, remove and keep, matched to the
 * collection's rows as the update matches them ([SkillRowMatch]), and the phases of the organization's projects that would
 * lose a removed skill. One read at a time per organization, as a change.
 */
@Service
class SkillUpdatePreviewService(
    private val collections: SkillCollectionRepository,
    private val skills: SkillRepository,
    private val mappings: ProjectPhaseSkillRepository,
    private val directories: SkillDirectories,
    private val fetcher: SkillFetcher,
    private val lock: SkillLibraryLock,
    private val room: SkillRoom,
) {
    /** What an update of collection [id] of [orgId] would bring: its source read again, or [upload] for an archive. */
    fun preview(
        orgId: UUID,
        id: UUID,
        upload: UploadedArchive?,
    ): SkillUpdatePreviewResponse {
        Caller.refuseDemo()
        val archive = upload?.let(ArchiveSource::of)
        return lock.locked(orgId) {
            val collection = collections.findByIdAndOrgId(id, orgId) ?: throw SkillRefusal.notFound(id)
            directories.staged(orgId) { stage ->
                val fetched =
                    try {
                        SkillSource.of(collection, archive).fetch(fetcher, stage)
                    } catch (e: CollectionProblem) {
                        throw SkillRefusal.readFailed(e.message)
                    }
                val existing = skills.findByCollectionId(id)
                val match = SkillRowMatch.of(existing, fetched.scan.skills)
                val found = fetched.scan.skills.sortedBy { it.name.lowercase() }
                val removed = existing.filterNot(match::keeps).sortedBy { it.name.lowercase() }
                SkillUpdatePreviewResponse(
                    commit = fetched.sourceRef,
                    skills = found.map { FoundSkills.of(it, match.rowOf(it)?.let(::markOf) ?: SkillMark.NONE) },
                    added = found.filter { match.rowOf(it) == null }.map { it.name },
                    removed = removed.map { it.name },
                    kept = found.filter { match.rowOf(it) != null }.map { it.name },
                    losing = losing(orgId, removed),
                    sizeBytes = fetched.bytes,
                    roomProblem = room.problem(orgId, fetched.bytes, except = id),
                )
            }
        }
    }

    /** The phases of [orgId]'s live projects that use one of [removed], by project and phase. */
    private fun losing(
        orgId: UUID,
        removed: List<Skill>,
    ): List<LosingPhaseResponse> {
        if (removed.isEmpty()) return emptyList()
        val names = removed.associate { requireNotNull(it.id) to it.name }
        return mappings
            .usesIn(orgId)
            .filter { it.skillId in names }
            .map { LosingPhaseResponse(project = it.projectName, phase = it.phase, skill = names.getValue(it.skillId)) }
    }

    private fun markOf(row: Skill) = SkillMark(row.needsTests, PhaseList.of(row.suggestedPhases))
}
