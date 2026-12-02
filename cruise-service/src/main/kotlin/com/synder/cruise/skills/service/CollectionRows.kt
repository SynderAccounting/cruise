package com.synder.cruise.skills.service

import com.synder.cruise.skills.domain.CollectionAccess
import com.synder.cruise.skills.domain.PhaseList
import com.synder.cruise.skills.domain.Skill
import com.synder.cruise.skills.domain.SkillCollection
import com.synder.cruise.skills.domain.SkillMark
import com.synder.cruise.skills.domain.SkillSourceType
import com.synder.cruise.skills.domain.SkillStatus
import com.synder.cruise.skills.repository.SkillCollectionProjectRepository
import com.synder.cruise.skills.repository.SkillCollectionRepository
import com.synder.cruise.skills.repository.SkillRepository
import java.time.Instant
import java.util.UUID
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * The rows of a collection whose files were fetched and read ([FetchedCollection]), each write in a transaction of its own:
 * a new collection's row, the projects it is for and a row per skill found, with the marks its installer gave it ([insert]),
 * or an updated collection's rows made what its files hold now ([sync]).
 */
@Component
class CollectionRows(
    private val collections: SkillCollectionRepository,
    private val skills: SkillRepository,
    private val access: SkillCollectionProjectRepository,
    transactionManager: PlatformTransactionManager,
) {
    private val transaction = TransactionTemplate(transactionManager)

    /**
     * Writes collection [id] of [orgId], [name], fetched from [source] for the projects [forProjects] names, by [by]; each
     * skill with its mark in [marks], by its name in lower case, and none when it has none.
     */
    fun insert(
        orgId: UUID,
        id: UUID,
        name: String,
        source: SkillSource,
        forProjects: CollectionAccess,
        by: String?,
        fetched: FetchedCollection,
        marks: Map<String, SkillMark>,
    ) {
        transaction.executeWithoutResult {
            collections.saveAndFlush(
                SkillCollection(
                    id = id,
                    orgId = orgId,
                    name = name,
                    sourceType = source.type,
                    pluginName = source.pluginName,
                    sourceUrl = fetched.sourceUrl,
                    sourceRef = fetched.sourceRef,
                    needsSetup = fetched.scan.needsSetup,
                    status = SkillStatus.READY,
                    installedBy = by,
                    allProjects = forProjects.allProjects,
                    sizeBytes = fetched.bytes,
                    newestCommit = fetched.sourceRef,
                    checkedAt = fetched.sourceRef?.let { Instant.now() },
                ),
            )
            access.replace(id, forProjects.projectIds)
            skills.saveAllAndFlush(
                fetched.scan.skills.map { scanned ->
                    newRow(orgId, id, scanned, marks[scanned.name.lowercase()] ?: SkillMark.NONE)
                },
            )
        }
    }

    /**
     * Makes collection [id]'s rows what [fetched] holds: a skill still found under its name keeps its row ([SkillRowMatch]),
     * so the phases that use it keep it, and so do its marks; those no longer found go, every phase's use of them with them,
     * and new ones are added, marked with nothing. Written once, as the transaction ends.
     */
    fun sync(
        id: UUID,
        fetched: FetchedCollection,
    ) {
        transaction.executeWithoutResult {
            val collection = collections.findById(id).orElseThrow { SkillRefusal.notFound(id) }
            val existing = skills.findByCollectionId(id)
            val match = SkillRowMatch.of(existing, fetched.scan.skills)
            val gone = existing.filterNot(match::keeps)
            if (gone.isNotEmpty()) skills.deleteAllInBatch(gone)
            val rows =
                fetched.scan.skills.map { scanned ->
                    match.rowOf(scanned)?.apply {
                        val state = SkillState.of(scanned)
                        name = scanned.name
                        description = scanned.description
                        path = state.path
                        hasScripts = scanned.hasScripts
                        status = state.status
                        error = state.error
                    } ?: newRow(collection.orgId, id, scanned, SkillMark.NONE)
                }
            skills.saveAll(rows)
            val now = Instant.now()
            if (collection.sourceType == SkillSourceType.ARCHIVE) collection.sourceUrl = fetched.sourceUrl
            collection.sourceRef = fetched.sourceRef
            collection.needsSetup = fetched.scan.needsSetup
            collection.sizeBytes = fetched.bytes
            collection.status = SkillStatus.READY
            collection.error = null
            collection.updatedAt = now
            if (fetched.sourceRef != null) {
                collection.newestCommit = fetched.sourceRef
                collection.checkedAt = now
            }
        }
    }

    companion object {
        /** What a refusal says when a collection's rows could not be written: why goes to the server's log alone. */
        const val NOT_SAVED = "Its skills could not be saved on the server: the server's log says why"
    }

    private fun newRow(
        orgId: UUID,
        collectionId: UUID,
        scanned: ScannedSkill,
        mark: SkillMark,
    ): Skill {
        val state = SkillState.of(scanned)
        return Skill(
            orgId = orgId,
            collectionId = collectionId,
            name = scanned.name,
            description = scanned.description,
            path = state.path,
            hasScripts = scanned.hasScripts,
            needsTests = mark.needsTests,
            suggestedPhases = PhaseList.textOf(mark.suggestedPhases),
            status = state.status,
            error = state.error,
        )
    }
}
