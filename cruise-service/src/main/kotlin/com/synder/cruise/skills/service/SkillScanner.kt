package com.synder.cruise.skills.service

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * Finds the skills of a collection's files: every `SKILL.md` four levels deep at most, outside `.git` and `node_modules`, no
 * link followed ([scan]) — or, for a Claude Code plugin, only those of the folders it keeps its skills in ([scanFolders]).
 * Each is read as its skill ([SkillFileReader]); a name is what a session invokes it by and what its link is called, so it
 * is letters, digits, dots, hyphens and underscores. A skill with the name of another of the collection's skills is kept
 * with the reason it cannot be used.
 */
object SkillScanner {
    const val SKILL_FILE = "SKILL.md"

    const val NO_DESCRIPTION = "SKILL.md has no description: a session would not know when to use it"

    const val ROOT_WITHOUT_NAME = "The SKILL.md at the collection's root names no skill: give it a name in its front matter"

    /** A name a session invokes and a link is called: a letter or a digit first, 120 characters at most. */
    private val NAME = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,119}$")

    private const val MAX_DEPTH = 4
    private val SKIPPED = setOf(".git", "node_modules")
    private val SETUP_SCRIPTS = listOf("setup", "setup.sh")

    /**
     * The skills under [root], by folder; [rootName] names a skill at the root itself, null when only its front matter may. No
     * more than one past [most] are read: more than [most] is more than a collection holds.
     */
    fun scan(
        root: File,
        rootName: String?,
        most: Int = Int.MAX_VALUE - 1,
    ): SkillScan {
        val base = root.toPath().toAbsolutePath().normalize()
        return scanOf(base, skillFiles(base, most + 1), rootName)
    }

    /** The skills of [folders] of [root] (paths from it, "" for the root), each holding a `SKILL.md`; [rootName] as for [scan]. */
    fun scanFolders(
        root: File,
        folders: List<String>,
        rootName: String?,
    ): SkillScan {
        val base = root.toPath().toAbsolutePath().normalize()
        return scanOf(
            base,
            folders.mapNotNull { ManifestPaths.fileIn(base, listOf(it, SKILL_FILE).filter(String::isNotEmpty).joinToString("/")) },
            rootName,
        )
    }

    /** Whether [name] can be a skill's name. */
    fun isName(name: String): Boolean = NAME.matches(name)

    private fun scanOf(
        base: Path,
        files: List<Path>,
        rootName: String?,
    ): SkillScan {
        val found = files.map { file -> SkillFileReader.read(base, file, rootName) }.sortedBy { it.path }
        return SkillScan(withoutDuplicates(found), SETUP_SCRIPTS.any { Files.isRegularFile(base.resolve(it), LinkOption.NOFOLLOW_LINKS) })
    }

    /** The `SKILL.md` files under [base], [most] at most. */
    private fun skillFiles(
        base: Path,
        most: Int,
    ): List<Path> {
        val files = mutableListOf<Path>()
        Files.walkFileTree(
            base,
            emptySet(),
            MAX_DEPTH,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(
                    dir: Path,
                    attrs: BasicFileAttributes,
                ): FileVisitResult = if (dir != base && dir.fileName.toString() in SKIPPED) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE

                override fun visitFile(
                    file: Path,
                    attrs: BasicFileAttributes,
                ): FileVisitResult {
                    if (attrs.isRegularFile && file.fileName.toString() == SKILL_FILE) files.add(file)
                    return if (files.size < most) FileVisitResult.CONTINUE else FileVisitResult.TERMINATE
                }

                override fun visitFileFailed(
                    file: Path,
                    exc: IOException,
                ): FileVisitResult = FileVisitResult.CONTINUE
            },
        )
        return files
    }

    /** Of the usable skills sharing a name in any case, the first by folder stays; each other one is kept with the reason. */
    private fun withoutDuplicates(found: List<ScannedSkill>): List<ScannedSkill> {
        val first = mutableMapOf<String, ScannedSkill>()
        return found.map { skill ->
            if (!skill.usable) return@map skill
            val taken = first.putIfAbsent(skill.name.lowercase(), skill) ?: return@map skill
            skill.copy(
                error =
                    "Another SKILL.md of this collection, in ${taken.path.ifEmpty { "its root" }}, is named ${taken.name}: " +
                        "a session could not tell them apart",
            )
        }
    }
}
