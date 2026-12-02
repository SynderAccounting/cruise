package com.synder.cruise.skills.service

import com.synder.cruise.shared.files.AgentFiles
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID
import mu.KotlinLogging

private val logger = KotlinLogging.logger {}

/**
 * A collection's files in an organization's library ([SkillDirectories.library]): its current files in a directory
 * `{id}.{revision}`, and the link `{id}` sessions read them through. A new revision moves in whole, then the link is
 * swapped to it in one rename, so a session never reads half of one. The revisions it replaced stay for the runs that
 * started with them, and go once none is live ([RevisionJanitor]). Every delete takes a link as itself, never what it
 * points at.
 */
object CollectionFiles {
    /** What a refusal says, before the file system's error, when a swap could not put a collection's files in place. */
    const val NOT_IN_PLACE = "Its files could not be put in place on the server"

    private const val REVISION_LENGTH = 12

    /**
     * Swaps collection [id]'s files for the prepared tree [files]: moves it in as a new revision, points the link at it in one
     * rename, and runs [write] — the rows that go with the files — while the link does. When the link cannot be pointed or
     * [write] fails, the link goes back to the revision it had — no link, when it had none — and the new revision is
     * deleted; the failure is thrown on. The revisions before stay: a session's sandbox shows a collection as its link led
     * when the session started, to the session's end, and the library's sweep deletes a revision once no live run has it.
     */
    fun swap(
        library: Path,
        id: UUID,
        files: Path,
        write: () -> Unit,
    ) {
        val before = revisionOf(library, id)
        val revision = moveIn(library, id, files)
        var swapped = false
        try {
            point(library, id, revision)
            write()
            swapped = true
        } finally {
            if (!swapped) {
                pointBack(library, id, before)
                deleteRevision(library, revision)
            }
        }
    }

    /** Moves the prepared tree [files] into [library] as a new revision of collection [id], without pointing at it yet; its name. */
    private fun moveIn(
        library: Path,
        id: UUID,
        files: Path,
    ): String {
        val revision = "$id.${UUID.randomUUID().toString().replace("-", "").take(REVISION_LENGTH)}"
        Files.move(files, library.resolve(revision), StandardCopyOption.ATOMIC_MOVE)
        return revision
    }

    /** Points collection [id]'s link at [revision], in one rename over the link it had. */
    private fun point(
        library: Path,
        id: UUID,
        revision: String,
    ) {
        val temp = library.resolve(".$id.${UUID.randomUUID()}.link")
        try {
            Files.createSymbolicLink(temp, Path.of(revision))
            Files.move(temp, library.resolve(id.toString()), StandardCopyOption.ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    /** The revision collection [id]'s link points at; null when it has no link, or one that is not the portal's own. */
    fun revisionOf(
        library: Path,
        id: UUID,
    ): String? {
        // Not a link (NotLinkException), or no link at all: no revision of the portal's.
        val target =
            try {
                Files.readSymbolicLink(library.resolve(id.toString())).toString()
            } catch (_: IOException) {
                return null
            }
        return target.takeIf { it.startsWith("$id.") && '/' !in it }
    }

    /** Whether collection [id]'s files are in place: its link leads to a directory of its own. */
    fun inPlace(
        library: Path,
        id: UUID,
    ): Boolean = revisionOf(library, id)?.let { Files.isDirectory(library.resolve(it), LinkOption.NOFOLLOW_LINKS) } == true

    /** Points collection [id]'s link back at [before], or deletes it when it had none; logged when it cannot. */
    private fun pointBack(
        library: Path,
        id: UUID,
        before: String?,
    ) {
        try {
            if (before == null) Files.deleteIfExists(library.resolve(id.toString())) else point(library, id, before)
        } catch (e: IOException) {
            logger.warn { "Could not put back the link of collection $id in $library: ${e.message}" }
        }
    }

    /** Deletes [revision] of collection [id]; logged when it cannot. */
    private fun deleteRevision(
        library: Path,
        revision: String,
    ) {
        if (!AgentFiles.deleteTree(library.resolve(revision).toFile(), library.toFile())) {
            logger.warn { "Could not delete all of $revision, a revision of a collection of skills, in $library" }
        }
    }
}
