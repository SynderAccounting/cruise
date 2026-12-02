package com.synder.cruise.skills.service

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import mu.KotlinLogging

private val logger = KotlinLogging.logger {}

/**
 * A plugin's skills name the plugin's folder as `${CLAUDE_PLUGIN_ROOT}`, which Claude Code sets for a plugin it loads — and
 * nothing sets for a skill installed on its own. So in the `.md` files of the plugin's skill folders, the literal
 * [VARIABLE] is replaced by the folder the collection's files are at for a session: the collection's link in the
 * organization's library, which the session sandbox shows at that same path. The bytes are replaced as they are, whatever
 * else a file holds; a file larger than [MAX_FILE] is left as it is.
 */
object PluginRootText {
    const val VARIABLE = "\${CLAUDE_PLUGIN_ROOT}"

    private const val MAX_FILE: Long = 8L * 1024 * 1024
    private val NEEDLE = VARIABLE.toByteArray(Charsets.UTF_8)

    /**
     * Replaces [VARIABLE] by [collectionPath] in the `.md` files of the [skillFolders] (paths from [root], "" for the root) of
     * the plugin at [root]; how many bytes the files grew by.
     */
    fun place(
        root: Path,
        skillFolders: List<String>,
        collectionPath: String,
    ): Long {
        val replacement = collectionPath.toByteArray(Charsets.UTF_8)
        val files = skillFolders.mapNotNull { ManifestPaths.folderIn(root, it) }.flatMap(::markdownUnder).distinct()
        return files.sumOf { replaceIn(it, replacement) }
    }

    /** Replaces [NEEDLE] by [replacement] in [file]; how many bytes it grew by. */
    private fun replaceIn(
        file: Path,
        replacement: ByteArray,
    ): Long {
        if (Files.size(file) > MAX_FILE) {
            logger.info { "Left ${file.fileName} of a plugin's skill as it is: it is larger than ${SkillArchive.sizeText(MAX_FILE)}" }
            return 0
        }
        val bytes = Files.readAllBytes(file)
        var at = indexOf(bytes, 0)
        if (at < 0) return 0
        val out = ByteArrayOutputStream(bytes.size + replacement.size)
        var from = 0
        while (at >= 0) {
            out.write(bytes, from, at - from)
            out.write(replacement)
            from = at + NEEDLE.size
            at = indexOf(bytes, from)
        }
        out.write(bytes, from, bytes.size - from)
        val replaced = out.toByteArray()
        Files.write(file, replaced)
        return (replaced.size - bytes.size).toLong()
    }

    private fun indexOf(
        bytes: ByteArray,
        from: Int,
    ): Int {
        var i = from
        while (i <= bytes.size - NEEDLE.size) {
            if (NEEDLE.indices.all { bytes[i + it] == NEEDLE[it] }) return i
            i++
        }
        return -1
    }

    private fun markdownUnder(folder: Path): List<Path> {
        val files = mutableListOf<Path>()
        Files.walkFileTree(
            folder,
            object : SimpleFileVisitor<Path>() {
                override fun visitFile(
                    file: Path,
                    attrs: BasicFileAttributes,
                ): FileVisitResult {
                    if (attrs.isRegularFile && file.fileName.toString().endsWith(".md")) files.add(file.normalize())
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(
                    file: Path,
                    exc: IOException,
                ): FileVisitResult = FileVisitResult.CONTINUE
            },
        )
        return files
    }
}
