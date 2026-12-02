package com.synder.cruise.skills.service

import com.synder.cruise.skills.dto.LeftOutResponse
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * What of a Claude Code plugin is not installed — everything but its skills — counted for its preview ([LeftOutResponse]):
 * its commands (`commands/`, and the paths its manifest names) and agents (`agents/`, the same) by their `.md` files, its
 * hooks (`hooks/hooks.json`, or a manifest's `hooks`), its MCP servers (`.mcp.json`, and the manifest's), and its other
 * parts — LSP servers (`.lsp.json`), output styles, themes, monitors. A path is read only inside the plugin ([ManifestPaths]);
 * one that is not is not counted.
 */
object PluginLeftOut {
    private const val MARKDOWN = ".md"

    /** Folders and files that are other parts of a plugin by default, and what they are. */
    private val OTHER_FILES = mapOf(".lsp.json" to "LSP servers", "output-styles" to "output styles", "themes" to "themes", "monitors" to "monitors")

    /** What of the plugin at [root], whose manifests name [components], is left out. */
    fun of(
        root: Path,
        components: PluginComponents,
    ): LeftOutResponse {
        val servers = components.mcpServers + (listOf(".mcp.json") + components.mcpFiles).flatMap { serversIn(root, it) }
        val other = PluginComponents.OTHER_KEYS.values.filter { it in components.other || it in otherFilesIn(root) }
        return LeftOutResponse(
            commands = markdownIn(root, listOf("commands") + components.commands.mapNotNull { ManifestPaths.inside(it) }),
            agents = markdownIn(root, listOf("agents") + components.agents.mapNotNull { ManifestPaths.inside(it) }),
            hooks = components.hooks || ManifestPaths.fileIn(root, "hooks/hooks.json") != null,
            mcpServers = servers.size,
            other = other,
        )
    }

    /** The `.md` files at or under each of [paths] inside [root], each counted once. */
    private fun markdownIn(
        root: Path,
        paths: List<String>,
    ): Int {
        val found = mutableSetOf<Path>()
        for (path in paths.distinct()) {
            ManifestPaths.fileIn(root, path)?.takeIf { it.fileName.toString().endsWith(MARKDOWN) }?.let { found.add(it) }
            ManifestPaths.folderIn(root, path)?.let { found.addAll(markdownUnder(it)) }
        }
        return found.size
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
                    if (attrs.isRegularFile && file.fileName.toString().endsWith(MARKDOWN)) files.add(file.normalize())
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

    /** The servers the MCP configuration at [path] inside [root] declares; none when it is not there or is no path inside. */
    private fun serversIn(
        root: Path,
        path: String,
    ): Set<String> {
        val inside = ManifestPaths.inside(path, bare = true) ?: return emptySet()
        val json = runCatching { JsonFiles.read(root, inside) }.getOrNull() ?: return emptySet()
        return PluginComponents.serversIn(json)
    }

    private fun otherFilesIn(root: Path): Set<String> =
        OTHER_FILES.filterKeys { Files.exists(root.resolve(it), LinkOption.NOFOLLOW_LINKS) }.values.toSet()
}
