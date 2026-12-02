package com.synder.cruise.skills.service

import java.io.IOException
import java.io.InputStream
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.util.zip.ZipException
import java.util.zip.ZipFile
import mu.KotlinLogging

private val logger = KotlinLogging.logger {}

/**
 * An uploaded `.zip` of skills unpacked into an empty directory of the portal's own. Safe whatever the archive says:
 * - an entry's name is a relative path of plain segments — none absolute, empty, `.` or `..`, none with a backslash, a
 *   drive letter or a control character; one that is not refuses the whole archive, naming it;
 * - a symbolic link is left out, and so is anything but a file or a folder; nothing is ever written through a link, since
 *   none is made;
 * - what a Mac adds to an archive (`__MACOSX/`, `.DS_Store`) is left out;
 * - the files and their bytes are counted as they are written, not as the archive claims, up to [CollectionLimits]; so are
 *   the folders, each before it is made — an empty one too, and how deep it is;
 * - a file that was executable stays executable ([ZipUnixModes]), and no other is made so.
 */
object SkillArchive {
    const val NOT_A_ZIP = "The file is not a zip archive that can be read"

    /** How a refusal names an archive. */
    private const val WHAT = "The archive"

    private const val TYPE_MASK = 0xF000
    private const val TYPE_FILE = 0x8000
    private const val TYPE_DIRECTORY = 0x4000
    private const val OWNER_EXECUTE = 0x40
    private const val BUFFER = 64 * 1024

    private val DRIVE = Regex("^[A-Za-z]:")
    private val CONTROL = Regex("[\\u0000-\\u001f\\u007f]")

    /** Unpacks [archive] into [target], an empty directory. Throws [CollectionProblem] saying why it cannot. */
    fun extract(
        archive: Path,
        target: Path,
        limits: CollectionLimits = CollectionLimits(),
    ) {
        val modes =
            try {
                ZipUnixModes.of(archive)
            } catch (e: IOException) {
                throw CollectionProblem(NOT_A_ZIP, e)
            }
        val zip =
            try {
                ZipFile(archive.toFile())
            } catch (e: IOException) {
                throw CollectionProblem(NOT_A_ZIP, e)
            }
        val root = target.toAbsolutePath().normalize()
        zip.use {
            try {
                unpack(it, modes, root, limits)
            } catch (e: ZipException) {
                throw CollectionProblem(NOT_A_ZIP, e)
            } catch (e: FileAlreadyExistsException) {
                throw CollectionProblem("The archive holds ${inArchive(root, e.file)} twice, or as a file and a folder: nothing was installed", e)
            } catch (e: IOException) {
                logger.warn { "An archive of skills could not be unpacked into $root: ${e.message}" }
                throw CollectionProblem("The archive could not be unpacked: nothing was installed", e)
            }
        }
    }

    /** [file], a path the unpacking reached under [root], as the archive names it: from its own root, never the server's. */
    private fun inArchive(
        root: Path,
        file: String?,
    ): String {
        val path = file?.let { runCatching { Path.of(it).toAbsolutePath().normalize() }.getOrNull() }
        return path?.takeIf { it.startsWith(root) && it != root }?.let { root.relativize(it).joinToString("/") } ?: "an entry"
    }

    private fun unpack(
        zip: ZipFile,
        modes: Map<String, Int>,
        target: Path,
        limits: CollectionLimits,
    ) {
        var files = 0
        var bytes = 0L
        val folders = HashSet<String>()
        for (entry in zip.entries()) {
            val segments = segmentsOf(entry.name) ?: throw outside(entry.name)
            if (segments.first() == "__MACOSX" || segments.last() == ".DS_Store") continue
            val path = target.resolve(segments.joinToString("/")).normalize()
            if (!path.startsWith(target) || path == target) throw outside(entry.name)
            // No mode: made elsewhere than on Unix, a plain file or folder.
            val mode = modes[entry.name] ?: 0
            val type = mode and TYPE_MASK
            val folder = entry.isDirectory || type == TYPE_DIRECTORY
            // A link, a device, a pipe: left out, and no folder made for it.
            if (!folder && type != 0 && type != TYPE_FILE) continue
            count(if (folder) segments else segments.dropLast(1), folders, limits)
            when {
                folder -> Files.createDirectories(path)
                else -> {
                    files++
                    if (files > limits.maxFiles) throw CollectionProblem(limits.tooManyFiles(WHAT))
                    Files.createDirectories(path.parent)
                    bytes += write(zip.getInputStream(entry), path, limits.maxBytes - bytes, limits)
                    if (mode and OWNER_EXECUTE != 0) Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwxr-xr-x"))
                }
            }
        }
    }

    /** Writes [input] to the new file [path]; how many bytes, throwing [CollectionProblem] past [room]. */
    private fun write(
        input: InputStream,
        path: Path,
        room: Long,
        limits: CollectionLimits,
    ): Long {
        var written = 0L
        input.use { source ->
            Files.newOutputStream(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { out ->
                val buffer = ByteArray(BUFFER)
                while (true) {
                    val n = source.read(buffer)
                    if (n < 0) break
                    written += n
                    if (written > room) {
                        throw CollectionProblem(
                            "The archive unpacks to more than ${sizeText(limits.maxBytes)}: a collection holds ${sizeText(limits.maxBytes)} at most",
                        )
                    }
                    out.write(buffer, 0, n)
                }
            }
        }
        return written
    }

    /**
     * Counts the folders of [segments] — each folder on the way down — into [folders], the archive's folders so far; throws
     * [CollectionProblem] when they are more, or deeper, than [limits] lets a collection hold, before any of them is made.
     */
    private fun count(
        segments: List<String>,
        folders: MutableSet<String>,
        limits: CollectionLimits,
    ) {
        if (segments.size > limits.maxDepth) throw CollectionProblem(limits.tooDeep(WHAT))
        for (depth in 1..segments.size) {
            if (folders.add(segments.subList(0, depth).joinToString("/")) && folders.size > limits.maxFolders) {
                throw CollectionProblem(limits.tooManyFolders(WHAT))
            }
        }
    }

    /** [name]'s plain segments — a folder's trailing slash aside — or null when it is not a safe relative path. */
    private fun segmentsOf(name: String): List<String>? {
        if (name.isEmpty() || name.startsWith("/") || '\\' in name || DRIVE.containsMatchIn(name) || CONTROL.containsMatchIn(name)) return null
        val segments = name.removeSuffix("/").split('/')
        return segments.takeIf { all -> all.none { it.isEmpty() || it == "." || it == ".." } }
    }

    /**
     * Why an archive with the entry [name] is refused. The name is what is wrong with it, so it is repeated as a message
     * repeats text it did not write ([ManifestPaths.shown]): no control character, and no longer than a message holds.
     */
    private fun outside(name: String) =
        CollectionProblem("The archive holds ${ManifestPaths.shown(name)}, a path outside its own folder: nothing was installed")

    /** [bytes] as a person reads a limit: whole megabytes where it is some. */
    internal fun sizeText(bytes: Long): String {
        val megabyte = 1024L * 1024
        return if (bytes >= megabyte && bytes % megabyte == 0L) "${bytes / megabyte} MB" else "$bytes bytes"
    }
}
