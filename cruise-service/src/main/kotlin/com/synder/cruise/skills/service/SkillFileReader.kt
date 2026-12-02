package com.synder.cruise.skills.service

import com.synder.cruise.shared.files.AgentFiles
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermission

/**
 * One `SKILL.md` of a collection read as its skill ([ScannedSkill]): named as its front matter names it, else as its folder
 * is called — the root's folder as the caller names it — with its description, and whether its folder runs scripts. A skill
 * with no description, no usable name or an unreadable front matter is kept with the reason it cannot be used.
 *
 * What is kept of it holds no control character, which the database would refuse: a name with one is refused, the reason
 * naming it without them, and a description is kept without them but its line breaks and tabs — and cut at
 * [MAX_DESCRIPTION] characters, as Claude Code cuts a skill's description in its own listing.
 */
internal object SkillFileReader {
    /** The longest description kept, its last character "…" when it was cut. */
    const val MAX_DESCRIPTION = 1536

    private const val MAX_SKILL_FILE: Long = 1024L * 1024
    private const val MAX_NAME = 120
    private val SKIPPED = setOf(".git", "node_modules")
    private val SCRIPT_FOLDERS = setOf("scripts", "bin")
    private val CONTROL = Regex("\\p{Cc}")
    private val CONTROL_BUT_SPACE = Regex("[\\p{Cc}&&[^\\t\\n\\r]]")

    /** The skill of [file], a `SKILL.md` under [base]; [rootName] names one at [base] itself, null when only its front matter may. */
    fun read(
        base: Path,
        file: Path,
        rootName: String?,
    ): ScannedSkill {
        val folder = file.parent
        val path = base.relativize(folder).joinToString("/")
        val folderName = if (path.isEmpty()) rootName else folder.fileName.toString()
        val scripts = runsScripts(folder)
        val text =
            AgentFiles.readText(file.toFile(), base.toFile(), MAX_SKILL_FILE)
                ?: return ScannedSkill(
                    clip(folderName ?: SkillScanner.SKILL_FILE),
                    null,
                    path,
                    scripts,
                    "SKILL.md could not be read: it is not a plain file of 1 MB at most",
                )
        val front =
            try {
                SkillFrontMatter.of(text)
            } catch (e: IllegalArgumentException) {
                return ScannedSkill(clip(folderName ?: SkillScanner.SKILL_FILE), null, path, scripts, e.message?.let(::shown))
            }
        val name = listOfNotNull(front.name, folderName).firstOrNull(SkillScanner::isName)
        val description = descriptionOf(front.description)
        val error =
            when {
                front.name != null && CONTROL.containsMatchIn(front.name) -> "SKILL.md names its skill with a control character: ${nameRule()}"
                name != null -> if (description == null) SkillScanner.NO_DESCRIPTION else null
                front.name != null -> "\"${shown(front.name)}\" cannot be a skill's name: ${nameRule()}"
                folderName == null -> SkillScanner.ROOT_WITHOUT_NAME
                else -> "\"${shown(folderName)}\" cannot be a skill's name: ${nameRule()}"
            }
        val kept = name ?: front.name ?: folderName ?: SkillScanner.SKILL_FILE
        return ScannedSkill(clip(shown(kept)), description, path, scripts, error)
    }

    /** [description] as it is kept: no control character but line breaks and tabs, [MAX_DESCRIPTION] characters at most; null when none is left. */
    fun descriptionOf(description: String?): String? {
        val text = description?.replace(CONTROL_BUT_SPACE, "")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (text.length <= MAX_DESCRIPTION) return text
        val head = text.take(MAX_DESCRIPTION - 1).let { if (it.last().isHighSurrogate()) it.dropLast(1) else it }
        return "$head…"
    }

    /** [text] without its control characters, as a name or a reason shows it. */
    private fun shown(text: String): String = text.replace(CONTROL, "").ifEmpty { SkillScanner.SKILL_FILE }

    /** Whether [folder] holds a `scripts/` or `bin/` folder, or an executable file anywhere below it. */
    private fun runsScripts(folder: Path): Boolean {
        if (SCRIPT_FOLDERS.any { Files.isDirectory(folder.resolve(it), LinkOption.NOFOLLOW_LINKS) }) return true
        var executable = false
        Files.walkFileTree(
            folder,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(
                    dir: Path,
                    attrs: BasicFileAttributes,
                ): FileVisitResult =
                    if (dir != folder && dir.fileName.toString() in SKIPPED) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE

                override fun visitFile(
                    file: Path,
                    attrs: BasicFileAttributes,
                ): FileVisitResult {
                    if (attrs.isRegularFile && isExecutable(file)) {
                        executable = true
                        return FileVisitResult.TERMINATE
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(
                    file: Path,
                    exc: IOException,
                ): FileVisitResult = FileVisitResult.CONTINUE
            },
        )
        return executable
    }

    private fun isExecutable(file: Path): Boolean =
        try {
            PosixFilePermission.OWNER_EXECUTE in Files.getPosixFilePermissions(file, LinkOption.NOFOLLOW_LINKS)
        } catch (e: IOException) {
            false
        }

    private fun nameRule() = "a name is letters, digits, dots, hyphens and underscores, a letter or a digit first, 120 characters at most"

    private fun clip(name: String): String = name.take(MAX_NAME)
}
