package com.synder.cruise.skills.service

import com.synder.cruise.security.Caller
import com.synder.cruise.skills.domain.SkillCollection
import com.synder.cruise.skills.domain.SkillSourceType
import com.synder.cruise.skills.dto.SkillCollectionResponse
import com.synder.cruise.skills.repository.SkillCollectionRepository
import java.io.IOException
import java.util.UUID
import mu.KotlinLogging
import org.springframework.core.NestedRuntimeException
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * A collection of skills fetched again from its source ([SkillSource.of]) — its repository at the commit the update's preview
 * read ([SkillUpdatePreviewService]), or the fixed archive uploaded for it — read in a staging directory, and swapped in with
 * its rows in one step ([CollectionFiles.swap], [CollectionRows.sync]). The row of every skill still found under its name
 * stays, so the phases that use it keep it; a skill no longer found goes, and with it every phase's use of it. A failed
 * update leaves the collection as it was, the reason kept on it ([CollectionFailures]) and said in the refusal; one whose
 * source moved on since its preview changes nothing either.
 */
@Service
class SkillUpdateService(
    private val collections: SkillCollectionRepository,
    private val directories: SkillDirectories,
    private val fetcher: SkillFetcher,
    private val view: SkillLibraryView,
    private val lock: SkillLibraryLock,
    private val room: SkillRoom,
    private val rows: CollectionRows,
    private val failures: CollectionFailures,
) {
    /**
     * Fetches collection [id] again — its source at [ref], the commit its preview read, or [upload] for an archive — reads it,
     * and swaps its files in one step. Answers the collection as it is now; a refusal says why the update failed. A source
     * fetched again is refused without [ref]: an update installs what was looked at.
     */
    fun update(
        orgId: UUID,
        id: UUID,
        upload: UploadedArchive?,
        ref: String?,
    ): SkillCollectionResponse {
        Caller.refuseDemo()
        val archive = upload?.let(ArchiveSource::of)
        return lock.locked(orgId) {
            val collection = collections.findByIdAndOrgId(id, orgId) ?: throw SkillRefusal.notFound(id)
            if (collection.sourceType != SkillSourceType.ARCHIVE && archive == null && ref.isNullOrBlank()) throw SkillRefusal.noRef(collection.name)
            directories.staged(orgId) { stage ->
                val source =
                    try {
                        SkillSource.of(collection, archive, ref?.trim())
                    } catch (e: CollectionProblem) {
                        throw failures.updateFailed(id, e.message, e)
                    }
                val read =
                    try {
                        source.fetch(fetcher, stage)
                    } catch (e: CollectionProblem) {
                        throw failures.updateFailed(id, e.message, e)
                    }
                if (source.movedOn(read)) throw SkillRefusal.updateSourceChanged(read.sourceUrl.orEmpty())
                val fetched =
                    try {
                        read.placedIn(directories.library(orgId), id)
                    } catch (e: IOException) {
                        logger.error(e) { "The files of collection ${collection.name} ($id) of organization $orgId could not be put in place" }
                        throw failures.updateFailed(id, CollectionFiles.NOT_IN_PLACE, e)
                    }
                room.problem(orgId, fetched.bytes, except = id)?.let { throw failures.updateFailed(id, it) }
                swapIn(orgId, collection, fetched)
                view.collection(orgId, id)
            }
        }
    }

    /**
     * Swaps [fetched] in as [collection]'s files and makes its rows what they hold ([CollectionFiles.swap]); when either fails,
     * the collection stays as it was, and why is kept on it and said in the refusal — the server's paths and errors in its
     * log alone.
     */
    private fun swapIn(
        orgId: UUID,
        collection: SkillCollection,
        fetched: FetchedCollection,
    ) {
        val id = collection.id
        try {
            CollectionFiles.swap(directories.ensureLibrary(orgId), id, fetched.dir) { rows.sync(id, fetched) }
        } catch (e: IOException) {
            logger.error(e) { "The files of collection ${collection.name} ($id) of organization $orgId could not be put in place" }
            throw failures.updateFailed(id, CollectionFiles.NOT_IN_PLACE, e)
        } catch (e: NestedRuntimeException) {
            logger.error(e) { "The skills of collection ${collection.name} ($id) of organization $orgId could not be saved" }
            throw failures.updateFailed(id, CollectionRows.NOT_SAVED, e)
        }
        logger.info { "Updated collection ${collection.name} ($id) of organization $orgId: ${fetched.scan.skills.size} skills" }
    }
}
