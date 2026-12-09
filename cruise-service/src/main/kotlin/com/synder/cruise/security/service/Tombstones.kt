package com.synder.cruise.security.service

import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import mu.KotlinLogging

private val logger = KotlinLogging.logger {}

/**
 * Directories set aside for deletion among the projects' directories, `{base}/.projects/.deleted-{name}-{epoch millis}`: a
 * deleted project's or organization's directory is renamed there at once ([moveAside]), so the request never waits for a tree
 * to go and a project made again with the same key gets a directory of its own. Removed in the background ([remove]), and
 * whatever a restart left behind at the next startup ([sweep]). Never follows a symbolic link: a link is deleted as itself.
 */
object Tombstones {
    /** What a moved-aside directory's name starts with: no storage key starts with a dot (`ck_projects_storage_key`). */
    const val PREFIX = ".deleted-"

    /** Renames [directory] to a tombstone beside it, named after [name]: the tombstone. Throws when the rename fails. */
    fun moveAside(
        directory: Path,
        name: String,
    ): Path {
        val tombstone = directory.resolveSibling("$PREFIX$name-${System.currentTimeMillis()}")
        Files.move(directory, tombstone, StandardCopyOption.ATOMIC_MOVE)
        return tombstone
    }

    /** Deletes [root] and everything in it; whether it is gone. Never throws: a failure is logged. */
    fun remove(root: Path): Boolean =
        try {
            deleteTree(root)
            true
        } catch (e: Exception) {
            logger.warn(e) { "Could not delete $root: ${e.message}" }
            false
        }

    /**
     * Deletes every tombstone in [projectsDir]: how many went, of how many there were; none when it cannot be listed. A live
     * project's directory is never one. Never throws.
     */
    fun sweep(projectsDir: Path): Swept {
        if (!Files.isDirectory(projectsDir, LinkOption.NOFOLLOW_LINKS)) return Swept(0, 0)
        val tombstones =
            try {
                Files.list(projectsDir).use { entries -> entries.filter { it.fileName.toString().startsWith(PREFIX) }.toList() }
            } catch (e: IOException) {
                logger.warn(e) { "Could not list $projectsDir for leftover deleted directories" }
                return Swept(0, 0)
            }
        return Swept(tombstones.count(::remove), tombstones.size)
    }

    /** What [sweep] did: [removed] of [found] tombstones. */
    data class Swept(
        val removed: Int,
        val found: Int,
    )

    /** Deletes [root] and everything in it, never following a symbolic link. */
    private fun deleteTree(root: Path) {
        Files.walkFileTree(
            root,
            object : SimpleFileVisitor<Path>() {
                override fun visitFile(
                    file: Path,
                    attrs: BasicFileAttributes,
                ): FileVisitResult {
                    Files.delete(file)
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(
                    dir: Path,
                    exc: IOException?,
                ): FileVisitResult {
                    if (exc != null) throw exc
                    Files.delete(dir)
                    return FileVisitResult.CONTINUE
                }
            },
        )
    }
}
