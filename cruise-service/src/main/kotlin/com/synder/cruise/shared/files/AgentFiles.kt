package com.synder.cruise.shared.files

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import mu.KotlinLogging

private val logger = KotlinLogging.logger {}

/**
 * How the portal touches a file in a tree an agent can write (a worktree, a clone with its `.git`, a project's directory and
 * everything in it). An agent can leave a symbolic link anywhere there, and the portal runs as the same user with every
 * secret in memory: reading `docs/KEY/implement.md -> /proc/self/environ` would put the database password on the Documents
 * tab, and a link into another organization's project would hand its files over or take the portal's writes and deletes.
 *
 * So every path is checked against the narrowest [root] the caller has: no component below it may be a link (the root's own
 * real path is the caller's), and nothing leads out of it. Reads take size-capped regular files opened without following a
 * link; writes go to a temporary file in the checked directory and move into place in one step, replacing a link rather
 * than writing through it; directories are made one level at a time; deletes never follow a link. A refusal is logged with
 * path and reason.
 */
object AgentFiles {
    /** The mode of a newly written file, as a plain write under the usual umask makes it. */
    private const val NEW_FILE_MODE = "rw-r--r--"

    /** The most of one file a read takes: no phase document, report or AGENTS.md comes near it. */
    const val MAX_BYTES: Long = 4L * 1024 * 1024

    /** Why [path] may not be touched inside [root]; null when it may. Every component below [root] is looked at, none followed. */
    fun refusal(
        path: File,
        root: File,
    ): String? {
        val base = root.toPath().toAbsolutePath().normalize()
        val target = path.toPath().toAbsolutePath().normalize()
        if (!target.startsWith(base)) return "$target is outside $base"
        val real =
            try {
                base.toRealPath()
            } catch (e: IOException) {
                return "$base cannot be resolved: ${e.message}"
            }
        var current = real
        for (name in base.relativize(target)) {
            if (name.toString().isEmpty()) continue
            current = current.resolve(name)
            if (Files.isSymbolicLink(current)) return "${base.resolve(real.relativize(current))} is a link"
            if (!Files.exists(current, LinkOption.NOFOLLOW_LINKS)) break
        }
        return null
    }

    fun isFile(
        file: File,
        root: File,
    ): Boolean = refusal(file, root) == null && Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)

    /** [file]'s text, or null when there is no such file or it is refused (logged). */
    fun readText(
        file: File,
        root: File,
        maxBytes: Long = MAX_BYTES,
    ): String? = readBytes(file, root, maxBytes)?.toString(Charsets.UTF_8)

    /** [readText]'s bytes. */
    fun readBytes(
        file: File,
        root: File,
        maxBytes: Long = MAX_BYTES,
    ): ByteArray? {
        val path = file.toPath()
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return null
        val why =
            refusal(file, root)
                ?: when {
                    !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) -> "not a regular file"
                    Files.size(path) > maxBytes -> "larger than $maxBytes bytes"
                    else -> null
                }
        if (why != null) {
            logger.warn { "Refused to read $file: $why" }
            return null
        }
        return try {
            Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS, StandardOpenOption.READ).use { it.readNBytes(maxBytes.toInt()) }
        } catch (e: IOException) {
            logger.warn { "Could not read $file: ${e.message}" }
            null
        }
    }

    fun writeText(
        file: File,
        root: File,
        text: String,
    ) = writeBytes(file, root, text.toByteArray(Charsets.UTF_8))

    /** Throws [AgentFileRefused] when the path is refused, and [IOException] when the write fails. */
    fun writeBytes(
        file: File,
        root: File,
        bytes: ByteArray,
    ) {
        val parent = ensureDir(file.absoluteFile.parentFile, root)
        refusal(file, root)?.takeUnless { Files.isSymbolicLink(file.toPath()) }?.let { refuse("write", file, it) }
        if (Files.isDirectory(file.toPath(), LinkOption.NOFOLLOW_LINKS)) refuse("write", file, "it is a directory")
        val temp = Files.createTempFile(parent.toPath(), ".${file.name}.", ".tmp")
        try {
            Files.write(temp, bytes)
            // Keeps the file's mode (rw-r--r-- for a new one), not the temporary file's 0600.
            runCatching { Files.setPosixFilePermissions(temp, modeOf(file.toPath())) }
            Files.move(temp, parent.toPath().resolve(file.name), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private fun modeOf(target: Path): Set<PosixFilePermission> =
        if (Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            Files.getPosixFilePermissions(target, LinkOption.NOFOLLOW_LINKS)
        } else {
            PosixFilePermissions.fromString(NEW_FILE_MODE)
        }

    /** [dir], made one level at a time where missing; throws [AgentFileRefused] when a level below [root] is a link or a file. */
    fun ensureDir(
        dir: File,
        root: File,
    ): File {
        val base = root.toPath().toAbsolutePath().normalize()
        // The root is the caller's own (a project's directory, a worktree), made when missing.
        if (!Files.exists(base, LinkOption.NOFOLLOW_LINKS)) Files.createDirectories(base)
        refusal(dir, root)?.let { refuse("make", dir, it) }
        var current = base
        for (name in base.relativize(dir.toPath().toAbsolutePath().normalize())) {
            if (name.toString().isEmpty()) continue
            current = current.resolve(name)
            if (Files.isSymbolicLink(current)) refuse("make", dir, "$current is a link")
            if (!Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)) {
                try {
                    Files.createDirectory(current)
                } catch (_: FileAlreadyExistsException) {
                    // Made a moment ago by another run, or something else is there: checked again below.
                }
                if (!Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)) {
                    refuse("make", dir, if (Files.isSymbolicLink(current)) "$current is a link" else "$current is not a directory")
                }
            }
        }
        return dir.absoluteFile
    }

    /** [dir]'s entries as they are: a link among them is listed, never followed. Empty when [dir] is missing or refused (logged). */
    fun list(
        dir: File,
        root: File,
    ): List<File> {
        val path = dir.toPath()
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return emptyList()
        val why =
            refusal(dir, root) ?: if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) null else "not a directory"
        if (why != null) {
            logger.warn { "Refused to list $dir: $why" }
            return emptyList()
        }
        return Files.newDirectoryStream(path).use { entries -> entries.map { it.toFile() }.sortedBy { it.name } }
    }

    /** Whether [entry] is itself a directory, not a link to one. */
    fun isDirectory(entry: File): Boolean = Files.isDirectory(entry.toPath(), LinkOption.NOFOLLOW_LINKS)

    /**
     * Deletes [path] and everything in it; a link anywhere is deleted as itself. Refused (logged) when a level above [path] is a
     * link, since the delete would land elsewhere, or when [path] is [root]. True when nothing is left; never throws.
     */
    fun deleteTree(
        path: File,
        root: File,
    ): Boolean {
        val target = path.toPath()
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) return true
        val why =
            refusal(path.absoluteFile.parentFile, root)
                ?: if (path.absoluteFile.normalize() == root.absoluteFile.normalize()) "it is the root" else null
        if (why != null) {
            logger.warn { "Refused to delete $path: $why" }
            return false
        }
        return try {
            if (Files.isSymbolicLink(target) || !Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
                Files.deleteIfExists(target)
                true
            } else {
                deleteWalk(target)
            }
        } catch (e: IOException) {
            logger.warn { "Could not delete all of $path: ${e.message}" }
            false
        }
    }

    /** [file] opened for a streamed answer, under [readText]'s rules but uncapped; null when missing or refused (logged). */
    fun openRead(
        file: File,
        root: File,
    ): InputStream? {
        val path = file.toPath()
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return null
        val why = refusal(file, root) ?: if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) null else "not a regular file"
        if (why != null) {
            logger.warn { "Refused to read $file: $why" }
            return null
        }
        return Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS, StandardOpenOption.READ)
    }

    /**
     * Deletes every entry of [container] that [stale] picks. A [container] that is a link is deleted as itself, and whatever it
     * points at stays. Answers how many went.
     */
    fun clear(
        container: File,
        root: File,
        stale: (File) -> Boolean = { true },
    ): Int {
        if (Files.isSymbolicLink(container.toPath())) return if (deleteTree(container, root)) 1 else 0
        return list(container, root).filter(stale).count { deleteTree(it, root) }
    }

    /** When [entry] itself was last modified, never what a link points at; 0 when it cannot be read. */
    fun lastModified(entry: File): Long =
        try {
            Files.getLastModifiedTime(entry.toPath(), LinkOption.NOFOLLOW_LINKS).toMillis()
        } catch (e: IOException) {
            0L
        }

    /** Deletes [root]'s tree without following links, going on past failures; what is already gone is no failure. True when nothing failed. */
    private fun deleteWalk(root: Path): Boolean {
        var failed = 0
        val tryDelete = { path: Path ->
            try {
                Files.deleteIfExists(path)
            } catch (e: IOException) {
                failed++
                logger.warn { "Could not delete $path: ${e.javaClass.simpleName}: ${e.message}" }
            }
        }
        Files.walkFileTree(
            root,
            object : SimpleFileVisitor<Path>() {
                override fun visitFile(
                    file: Path,
                    attrs: BasicFileAttributes,
                ): FileVisitResult {
                    tryDelete(file)
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(
                    file: Path,
                    exc: IOException,
                ): FileVisitResult {
                    if (exc !is NoSuchFileException) {
                        failed++
                        logger.warn { "Could not delete $file: ${exc.javaClass.simpleName}: ${exc.message}" }
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(
                    dir: Path,
                    exc: IOException?,
                ): FileVisitResult {
                    if (exc != null && exc !is NoSuchFileException) {
                        failed++
                        logger.warn { "Could not read all of $dir: ${exc.javaClass.simpleName}: ${exc.message}" }
                    }
                    tryDelete(dir)
                    return FileVisitResult.CONTINUE
                }
            },
        )
        return failed == 0
    }

    private fun refuse(
        what: String,
        file: File,
        why: String,
    ): Nothing {
        logger.warn { "Refused to $what $file: $why" }
        throw AgentFileRefused("refused to $what $file: $why")
    }
}
