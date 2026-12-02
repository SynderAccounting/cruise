package com.synder.cruise.skills.service

import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import mu.KotlinLogging

private val logger = KotlinLogging.logger {}

/**
 * A fetched collection made fit to keep, before anything reads it ([prepare]): every symbolic link is dropped — the link
 * itself, never what it points at — and so is every `.git` and anything that is neither a file nor a folder. What is left
 * is counted against [CollectionLimits]. No link is followed on the way. A refusal names a file from the tree's root, never
 * the server's folders.
 *
 * A clone is measured against the same limits while git still writes it ([pastLimits]), so it can be stopped before it
 * fills the disk; what git changes meanwhile is counted at the next look.
 */
object CollectionTree {
    /**
     * Prepares the tree at [root]; the bytes of the files it keeps, which the organization's room for skills counts. [what]
     * names the source in a refusal ("The repository"). Throws [CollectionProblem].
     */
    fun prepare(
        root: Path,
        limits: CollectionLimits,
        what: String,
    ): Long {
        val tally = Tally(root, limits, what)
        Files.walkFileTree(
            root,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(
                    dir: Path,
                    attrs: BasicFileAttributes,
                ): FileVisitResult {
                    if (dir != root && dir.fileName.toString() == GIT) {
                        deleteTree(dir)
                        return FileVisitResult.SKIP_SUBTREE
                    }
                    tally.folder(dir)?.let { throw CollectionProblem(it) }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(
                    file: Path,
                    attrs: BasicFileAttributes,
                ): FileVisitResult {
                    if (!attrs.isRegularFile || file.fileName.toString() == GIT) {
                        Files.delete(file)
                        return FileVisitResult.CONTINUE
                    }
                    tally.file(attrs.size())?.let { throw CollectionProblem(it) }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(
                    file: Path,
                    exc: IOException,
                ): FileVisitResult {
                    val at = root.relativize(file).joinToString("/").ifEmpty { "its root" }
                    logger.warn { "A collection's files could not be read at $file: ${exc.message}" }
                    throw CollectionProblem("$what could not be read at $at", exc)
                }
            },
        )
        return tally.bytes
    }

    /**
     * Why the tree at [root], which git is writing now, is past [limits] — null while it is not, and while it is not there
     * yet. Nothing is changed. Git's own copy of the repository (its `.git`, the pack it is fetching) counts apart from the
     * files it checks out: past [CollectionLimits.maxBytes] it holds more than a collection may, before a file is written.
     */
    fun pastLimits(
        root: Path,
        limits: CollectionLimits,
        what: String,
    ): String? {
        val tally = Tally(root, limits, what)
        val git = root.resolve(GIT)
        var gitBytes = 0L
        var reason: String? = null
        Files.walkFileTree(
            root,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(
                    dir: Path,
                    attrs: BasicFileAttributes,
                ): FileVisitResult {
                    if (!dir.startsWith(git)) reason = tally.folder(dir)
                    return if (reason == null) FileVisitResult.CONTINUE else FileVisitResult.TERMINATE
                }

                override fun visitFile(
                    file: Path,
                    attrs: BasicFileAttributes,
                ): FileVisitResult {
                    if (!attrs.isRegularFile) return FileVisitResult.CONTINUE
                    if (file.startsWith(git)) {
                        gitBytes += attrs.size()
                        if (gitBytes > limits.maxBytes) reason = limits.tooLarge(what)
                    } else {
                        reason = tally.file(attrs.size())
                    }
                    return if (reason == null) FileVisitResult.CONTINUE else FileVisitResult.TERMINATE
                }

                // Written, renamed or removed by git meanwhile: the next look counts it.
                override fun visitFileFailed(
                    file: Path,
                    exc: IOException,
                ): FileVisitResult = FileVisitResult.CONTINUE

                // A folder git removed while it was read: the same.
                override fun postVisitDirectory(
                    dir: Path,
                    exc: IOException?,
                ): FileVisitResult = FileVisitResult.CONTINUE
            },
        )
        return reason
    }

    /** Deletes [dir] and everything in it, a link as itself. */
    private fun deleteTree(dir: Path) {
        Files.walkFileTree(
            dir,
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

    /** The folders, files and bytes of the tree at [root] counted one by one: each count answers why the tree is past [limits], or null. */
    private class Tally(
        private val root: Path,
        private val limits: CollectionLimits,
        private val what: String,
    ) {
        private var folders = 0
        private var files = 0

        /** The bytes of the files counted so far. */
        var bytes = 0L
            private set

        fun folder(dir: Path): String? {
            if (dir == root) return null
            folders++
            return when {
                root.relativize(dir).nameCount > limits.maxDepth -> limits.tooDeep(what)
                folders > limits.maxFolders -> limits.tooManyFolders(what)
                else -> null
            }
        }

        fun file(size: Long): String? {
            files++
            bytes += size
            return when {
                files > limits.maxFiles -> limits.tooManyFiles(what)
                bytes > limits.maxBytes -> limits.tooManyBytes(what)
                else -> null
            }
        }
    }

    private const val GIT = ".git"
}
