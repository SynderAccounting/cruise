package com.synder.cruise.skills.service

import com.synder.cruise.security.Caller
import com.synder.cruise.skills.domain.CollectionAccess
import com.synder.cruise.skills.domain.SkillMark
import com.synder.cruise.skills.dto.SkillCollectionResponse
import com.synder.cruise.skills.dto.SkillPreviewResponse
import com.synder.cruise.skills.repository.SkillCollectionRepository
import java.io.IOException
import java.util.UUID
import mu.KotlinLogging
import org.hibernate.exception.ConstraintViolationException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * Collections of skills read and installed from a source ([SkillSource]). A preview fetches and reads the files as an install
 * does, and installs nothing. An install fetches and reads them in a staging directory first ([SkillFetcher]); only what was
 * read whole moves into the library ([CollectionFiles]), and only then are the rows written ([CollectionRows]) — so a failed
 * install leaves no directory and no row, the refusal saying why. Files past the organization's room for skills
 * ([SkillRoom]) are read, not installed.
 */
@Service
class SkillInstallService(
    private val collections: SkillCollectionRepository,
    private val directories: SkillDirectories,
    private val fetcher: SkillFetcher,
    private val view: SkillLibraryView,
    private val lock: SkillLibraryLock,
    private val room: SkillRoom,
    private val rows: CollectionRows,
    private val accessCheck: CollectionAccessCheck,
    private val readiness: ClaudeReadiness,
) {
    /**
     * What [source] holds, read as an install reads it — a repository at its newest commit — and installing nothing, to be
     * installed as [name] (the source's own when null): for a manager to look at before installing it. One read at a time per
     * organization, as a change; none while Claude is not ready for the organization's sessions ([ClaudeReadiness]).
     */
    fun preview(
        orgId: UUID,
        source: SkillSource,
        name: String? = null,
    ): SkillPreviewResponse {
        val chosen = source.nameOf(name)
        Caller.refuseDemo()
        readiness.require(orgId)
        room.collectionsProblem(orgId)?.let { throw SkillRefusal.readFailed(it) }
        return lock.locked(orgId) {
            directories.staged(orgId) { stage ->
                val fetched =
                    try {
                        source.fetch(fetcher, stage)
                    } catch (e: CollectionProblem) {
                        throw SkillRefusal.readFailed(e.message)
                    }
                SkillPreviewResponse(
                    name = chosen,
                    sourceType = source.type,
                    sourceUrl = fetched.sourceUrl,
                    sourceRef = fetched.sourceRef,
                    needsSetup = fetched.scan.needsSetup,
                    sizeBytes = fetched.bytes,
                    roomProblem = room.problem(orgId, fetched.bytes),
                    // Nobody marked them yet: a new collection's skills have no marks.
                    skills =
                        fetched.scan.skills
                            .sortedBy { it.name.lowercase() }
                            .map { FoundSkills.of(it, SkillMark.NONE) },
                    leftOut = fetched.plugin?.leftOut,
                )
            }
        }
    }

    /**
     * Installs the skills of [source] as collection [name] — the source's own name when null ([SkillSource.nameOf]) — for the
     * projects [forProjects] names, installed [by] whom, each skill with its mark in [marks] by its name in lower case. A
     * source pinned at the commit a preview read ([SkillSource.ref]) is refused once it has moved on; and nothing is
     * installed while Claude is not ready for the organization's sessions ([ClaudeReadiness]).
     */
    fun install(
        orgId: UUID,
        source: SkillSource,
        name: String?,
        forProjects: CollectionAccess,
        by: String?,
        marks: Map<String, SkillMark> = emptyMap(),
    ): SkillCollectionResponse {
        val chosen = source.nameOf(name)
        Caller.refuseDemo()
        readiness.require(orgId)
        return lock.locked(orgId) {
            if (collections.existsByOrgIdAndNameIgnoreCase(orgId, chosen)) throw SkillRefusal.nameTaken(chosen)
            room.collectionsProblem(orgId)?.let { throw SkillRefusal.installFailed(it) }
            val checked = accessCheck.checked(orgId, forProjects)
            directories.staged(orgId) { stage ->
                val read =
                    try {
                        source.fetch(fetcher, stage)
                    } catch (e: CollectionProblem) {
                        throw SkillRefusal.installFailed(e.message)
                    }
                if (source.movedOn(read)) throw SkillRefusal.sourceChanged(read.sourceUrl.orEmpty())
                val id = UUID.randomUUID()
                put(orgId, id, chosen) {
                    val fetched = read.placedIn(directories.library(orgId), id)
                    room.problem(orgId, fetched.bytes)?.let { throw SkillRefusal.installFailed(it) }
                    CollectionFiles.swap(directories.ensureLibrary(orgId), id, fetched.dir) {
                        rows.insert(orgId, id, chosen, source, checked, by, fetched, marks)
                    }
                }
                logger.info { "Installed collection $chosen ($id) of organization $orgId: ${read.scan.skills.size} skills from ${read.sourceUrl}" }
                view.collection(orgId, id)
            }
        }
    }

    /**
     * [work], which puts collection [id], [chosen], of [orgId] in place — its files and rows — refused as the name taken only
     * when the database says the organization holds the name already; any other failure is logged, and refused without the
     * server's paths.
     */
    private fun put(
        orgId: UUID,
        id: UUID,
        chosen: String,
        work: () -> Unit,
    ) {
        try {
            work()
        } catch (e: DataIntegrityViolationException) {
            if (violated(e) == NAME_CONSTRAINT) throw SkillRefusal.nameTaken(chosen).apply { initCause(e) }
            logger.error(e) { "The skills of collection $chosen ($id) of organization $orgId could not be saved" }
            throw SkillRefusal.installFailed(CollectionRows.NOT_SAVED).apply { initCause(e) }
        } catch (e: IOException) {
            logger.error(e) { "The files of collection $chosen ($id) of organization $orgId could not be put in place" }
            throw SkillRefusal.installFailed(CollectionFiles.NOT_IN_PLACE).apply { initCause(e) }
        }
    }

    /** The constraint [e] says was broken, as the database names it; null when it names none. */
    private fun violated(e: DataIntegrityViolationException): String? =
        generateSequence<Throwable>(e) { it.cause }.filterIsInstance<ConstraintViolationException>().firstOrNull()?.constraintName

    private companion object {
        /** The organization's names of its collections, once each in any case. */
        const val NAME_CONSTRAINT = "uq_skill_collections_org_name"
    }
}
