package com.synder.cruise.skills.service

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/**
 * Where a Claude Code plugin keeps its skills — the only folders of it read for skills: each folder of `skills/` holding a
 * `SKILL.md`; each path its manifest names under `skills` (a skill's folder itself, or a folder of skills' folders), which
 * adds to `skills/`; and the plugin's root, when it holds a `SKILL.md` and has no `skills/` — a plugin that is one skill. No
 * other `SKILL.md` of its files is a skill. A path its manifest names must be a folder inside it ([ManifestPaths]).
 */
object PluginFolders {
    private const val SKILLS = "skills"

    /**
     * The folders of the plugin at [root] that hold its skills, by path from the root ("" for the root itself), each once.
     * Throws [CollectionProblem] for a path of [components] that is no folder inside the plugin.
     */
    fun skillsOf(
        root: Path,
        components: PluginComponents,
    ): List<String> {
        val folders = linkedSetOf<String>()
        folders += skillFoldersIn(root, SKILLS)
        for (named in components.skills) {
            val shown = ManifestPaths.shown(named)
            val path = ManifestPaths.inside(named) ?: throw CollectionProblem("The plugin's manifest names $shown for skills: $NOT_INSIDE")
            val folder = ManifestPaths.folderIn(root, path) ?: throw CollectionProblem("The plugin's manifest names $shown for skills: $NOT_A_FOLDER")
            val oneSkill = Files.isRegularFile(folder.resolve(SkillScanner.SKILL_FILE), LinkOption.NOFOLLOW_LINKS)
            folders.addAll(if (oneSkill) listOf(path) else skillFoldersIn(root, path))
        }
        val ownSkillsFolder = ManifestPaths.folderIn(root, SKILLS) != null
        if (!ownSkillsFolder && ManifestPaths.fileIn(root, SkillScanner.SKILL_FILE) != null) folders += ""
        return folders.toList()
    }

    /** The folders right inside [path] of [root] that hold a `SKILL.md`, by path from [root], in name order. */
    private fun skillFoldersIn(
        root: Path,
        path: String,
    ): List<String> {
        val folder = ManifestPaths.folderIn(root, path) ?: return emptyList()
        return Files.list(folder).use { entries ->
            entries
                .filter { Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) }
                .filter { Files.isRegularFile(it.resolve(SkillScanner.SKILL_FILE), LinkOption.NOFOLLOW_LINKS) }
                .map { listOf(path, it.fileName.toString()).filter(String::isNotEmpty).joinToString("/") }
                .sorted()
                .toList()
        }
    }

    private const val NOT_INSIDE = "a skill's path is written from the plugin's folder, ./skills, and stays inside it"
    private const val NOT_A_FOLDER = "it is no folder of the plugin"
}
