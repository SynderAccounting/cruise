package com.synder.cruise.skills.service

import com.synder.cruise.shared.files.AgentFiles
import com.synder.cruise.skills.repository.SkillCollectionRepository
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Keeps an organization's library of skills ([SkillDirectories.library]) to what is used. A collection that has a row, or
 * that a live run leads through ([SkillFilesInUse]), keeps its link and the revision its link points at; every revision a
 * live run resolved stays too. Everything else the portal names there goes: the link and the revisions of a collection
 * with no row and no live run (removed), a revision no link points at and no live run resolved (replaced by an update),
 * and the temporary link of a swap a crash cut short. Anything else in the library is left as it is.
 *
 * What goes is first put aside — moved out of the library in one rename each, under the organization's lock
 * ([SkillLibraryLock]) — and deleted after the lock is let go: a large revision takes a while to delete, and no install
 * waits for that.
 */
@Component
class RevisionJanitor(
    private val skillCollectionRepository: SkillCollectionRepository,
    private val skillDirectories: SkillDirectories,
    private val skillFilesInUse: SkillFilesInUse,
) {
    /**
     * Moves what nothing keeps of [orgId]'s library into a directory of its own in the organization's staging directory, and
     * answers that directory for [delete]; null when nothing was moved. Called under the organization's lock, so no install
     * or update is half done meanwhile. Never throws: what fails is logged, and the next sweep tries again.
     */
    fun putAside(orgId: UUID): Path? =
        try {
            val library = skillDirectories.library(orgId).toPath()
            if (!Files.isDirectory(library, LinkOption.NOFOLLOW_LINKS)) {
                null
            } else {
                val rows = skillCollectionRepository.findByOrgIdOrderByInstalledAtAsc(orgId).mapTo(mutableSetOf()) { it.id }
                skillFilesInUse.settled {
                    val stale = stale(library, rows + skillFilesInUse.collections(orgId), skillFilesInUse.revisions(orgId))
                    if (stale.isEmpty()) null else moveAside(orgId, library, stale)
                }
            }
        } catch (e: Exception) {
            // It runs as a change lets go of the organization's lock, and as a run closes: nothing of theirs may fail for it.
            logger.warn { "The library of skills of organization $orgId was not swept: ${e.javaClass.simpleName}: ${e.message}" }
            null
        }

    /** Deletes [aside], what [putAside] moved out of a library into its staging directory, with no link followed; never throws. */
    fun delete(aside: Path?) {
        if (aside == null) return
        if (!AgentFiles.deleteTree(aside.toFile(), aside.parent.toFile())) {
            logger.warn { "Could not delete all of $aside, what was swept out of a library of skills" }
        }
    }

    /** The entries of [library] nothing keeps: [kept] collections keep their link and its revision, [running] revisions stay. */
    private fun stale(
        library: Path,
        kept: Set<UUID>,
        running: Set<String>,
    ): List<String> {
        val current = kept.mapNotNullTo(mutableSetOf()) { CollectionFiles.revisionOf(library, it) }
        return AgentFiles.list(library.toFile(), library.toFile()).map { it.name }.filter { name ->
            val collection = collectionOf(name.removePrefix("."))
            when {
                collection == null -> false
                name == collection.toString() -> collection !in kept
                name.startsWith(".") -> name.endsWith(LINK_SUFFIX)
                else -> name !in current && name !in running
            }
        }
    }

    /** Moves [names] out of [library] into a new directory in [orgId]'s staging directory; that directory. */
    private fun moveAside(
        orgId: UUID,
        library: Path,
        names: List<String>,
    ): Path {
        val aside = AgentFiles.ensureDir(File(skillDirectories.staging(orgId), "$SWEPT${UUID.randomUUID()}"), skillDirectories.projectsDir()).toPath()
        val moved =
            names.count { name ->
                try {
                    Files.move(library.resolve(name), aside.resolve(name), StandardCopyOption.ATOMIC_MOVE)
                    true
                } catch (e: IOException) {
                    logger.warn { "Could not sweep $name out of the library of skills of organization $orgId: ${e.message}" }
                    false
                }
            }
        logger.info { "Swept $moved entries no collection and no live run keeps out of the library of skills of organization $orgId" }
        return aside
    }

    private companion object {
        /** A collection id as the portal writes it: 36 characters, lower case. */
        const val ID_LENGTH = 36
        const val LINK_SUFFIX = ".link"
        const val SWEPT = "swept-"

        /** The collection [name] — a link, a revision or a swap's temporary link without its dot — is of; null for none. */
        fun collectionOf(name: String): UUID? {
            val head = name.take(ID_LENGTH)
            if (name.length > ID_LENGTH && name[ID_LENGTH] != '.') return null
            return runCatching { UUID.fromString(head) }.getOrNull()?.takeIf { it.toString() == head }
        }
    }
}
