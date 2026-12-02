package com.synder.cruise.delivery.engine

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID
import mu.KotlinLogging

private val logger = KotlinLogging.logger {}

/**
 * The server's files a project's Claude config directory starts from, each placed once ([ClaudeProcessEnvironment]): a
 * file copied, a directory linked — never over what the project's directory has of its own. Two first runs at once each
 * find the copy or the link whole: it is made at a temporary name and moved into place in one step.
 */
internal object ClaudeConfigCopies {
    /** [target] made a copy of the server's file [source], unless [target] exists; nothing when the server has none. */
    fun copyOnce(
        source: Path,
        target: Path,
    ) {
        // The server's own file, never a link: its directory is the root project's sessions' too.
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS) || !Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) return
        if (placeOnce(target) { temp -> Files.copy(source, temp) }) {
            logger.info { "Copied $source into ${target.parent}, a project's Claude config directory" }
        }
    }

    /** [target] made a link to the server directory [source], unless [target] exists; nothing when the server has none. */
    fun linkOnce(
        source: Path,
        target: Path,
    ) {
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS) || !Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)) return
        if (placeOnce(target) { temp -> Files.createSymbolicLink(temp, source.toAbsolutePath()) }) {
            logger.info { "Linked $source into ${target.parent}, a project's Claude config directory" }
        }
    }

    /** Moves what [make] writes at a temporary name into place as [target] in one step, so no run finds half a copy. True if placed. */
    private fun placeOnce(
        target: Path,
        make: (Path) -> Unit,
    ): Boolean {
        val temp = target.resolveSibling(".${target.fileName}.${UUID.randomUUID()}.tmp")
        try {
            make(temp)
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) return false
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE)
            return true
        } catch (e: IOException) {
            // Another first run placed it a moment ago.
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) return false
            throw e
        } finally {
            try {
                Files.deleteIfExists(temp)
            } catch (e: IOException) {
                logger.warn { "Could not delete $temp, a temporary copy: ${e.message}" }
            }
        }
    }
}
