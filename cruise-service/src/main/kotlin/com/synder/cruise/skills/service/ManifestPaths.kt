package com.synder.cruise.skills.service

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/**
 * A path a plugin marketplace or a plugin's manifest names: relative to its root and written from it, `./plugins/x` — never
 * absolute, never with `..`, an empty part, a backslash or a control character. Each is checked before anything is read
 * through it, and read only inside the root, through no link.
 */
object ManifestPaths {
    private const val MAX = 500
    private const val SHOWN = 200
    private val CONTROL = Regex("\\p{Cc}")

    /**
     * [text] as a path inside its root, without `./` and a trailing `/`: empty for the root itself; null when it is no such
     * path. [bare] lets it leave out the `./`, as a marketplace's plugin named under its plugin root may.
     */
    fun inside(
        text: String,
        bare: Boolean = false,
    ): String? {
        val path = text.trim()
        if (path.isEmpty() || path.length > MAX || '\\' in path || CONTROL.containsMatchIn(path)) return null
        if (path == "." || path == "./") return ""
        val rest =
            when {
                path.startsWith("./") -> path.removePrefix("./")
                bare && !path.startsWith("/") -> path
                else -> return null
            }
        val segments = rest.trimEnd('/').split('/')
        return segments.takeIf { all -> all.none { it.isEmpty() || it == "." || it == ".." } }?.joinToString("/")
    }

    /** [text] as a message repeats it: no control character, [SHOWN] characters at most. */
    fun shown(text: String): String = text.replace(CONTROL, "").trim().take(SHOWN)

    /** [relative], a path [inside] gave, as a folder of [root] reached through no link; null when it is not one. */
    fun folderIn(
        root: Path,
        relative: String,
    ): Path? = existing(root, relative)?.takeIf { Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) }

    /** [relative] as a plain file of [root] reached through no link; null when it is not one. */
    fun fileIn(
        root: Path,
        relative: String,
    ): Path? = existing(root, relative)?.takeIf { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }

    /** [relative] under [root], each part of the way a folder of its own and no link; null when it leaves [root] or is not there. */
    private fun existing(
        root: Path,
        relative: String,
    ): Path? {
        val base = root.toAbsolutePath().normalize()
        var at = base
        for (part in relative.split('/').filter { it.isNotEmpty() }) {
            if (!Files.isDirectory(at, LinkOption.NOFOLLOW_LINKS)) return null
            at = at.resolve(part)
            if (Files.isSymbolicLink(at)) return null
        }
        return at.normalize().takeIf { it.startsWith(base) && Files.exists(it, LinkOption.NOFOLLOW_LINKS) }
    }
}
