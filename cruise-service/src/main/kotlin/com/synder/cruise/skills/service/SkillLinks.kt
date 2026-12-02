package com.synder.cruise.skills.service

import com.synder.cruise.shared.files.AgentFiles
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import mu.KotlinLogging

private val logger = KotlinLogging.logger {}

/**
 * A project's Claude `skills/` made what the project's sessions get: a directory of its own — a `skills` that is a link,
 * as a project directory made before had it to the server's, is replaced, the link deleted as itself — holding one link per
 * wanted skill, by the name a session invokes it by. A link that is wanted no more is deleted, unless a live run of the
 * project was given it ([SkillFilesInUse]): that one goes with a refresh once no live run holds it. A link whose target
 * changed is put anew. A folder or a file a session made by a wanted name is moved out — into the staging directory, in
 * one rename, and deleted there with no link followed — and the link takes its place: the skill the project is given wins
 * its name. Whatever else a session made there is left as it is.
 *
 * Sessions write in the project's directory, so a session could swap a folder for a link between a check and a write. Every
 * step here works through directories opened without following a link — the project's, its Claude directory, its `skills`
 * ([SecureDirectoryStream]) — and every link is made in a staging directory of the portal's own, then renamed into the
 * opened `skills` in one step. Nothing is ever written through a link. One refresh of a project at a time.
 */
object SkillLinks {
    const val SKILLS_DIR = "skills"

    private val locks = ConcurrentHashMap<String, Any>()

    /**
     * Makes [projectRoot]'s Claude directory, [claudeDir] inside it, hold `skills/` with a link per [wanted] name to its folder,
     * through [staging], a directory of the portal's own on the same file system. A link no longer wanted stays when its name
     * is [held] — asked during the refresh, so a run held before it began is never undone. Never throws: what fails is logged
     * and the session starts with what is there.
     */
    fun refresh(
        projectRoot: Path,
        wanted: Map<String, Path>,
        staging: Path,
        claudeDir: String,
        held: () -> Set<String> = { emptySet() },
    ) {
        val root = projectRoot.toAbsolutePath().normalize()
        synchronized(locks.computeIfAbsent(root.toString()) { Any() }) {
            try {
                Files.createDirectories(staging)
                secure(root).use { project ->
                    project.newDirectoryStream(Path.of(claudeDir), LinkOption.NOFOLLOW_LINKS).use { claude ->
                        secure(staging).use { stage ->
                            skillsOf(claude, stage, staging).use { skills ->
                                val skillsPath = root.resolve(claudeDir).resolve(SKILLS_DIR)
                                sync(skills, stage, staging, skillsPath, wanted.filterKeys(::isEntryName), held())
                            }
                        }
                    }
                }
            } catch (e: IOException) {
                logger.warn { "The skills of $root were not linked: ${e.javaClass.simpleName}: ${e.message}" }
            }
        }
    }

    /** Whether [name] is one plain entry of a directory: no slash, not hidden, neither `.` nor `..`. */
    fun isEntryName(name: String): Boolean = name.isNotEmpty() && '/' !in name && '\u0000' !in name && !name.startsWith(".")

    /** The Claude directory's `skills`, opened: made when missing, a link in its place deleted as itself first. */
    private fun skillsOf(
        claude: SecureDirectoryStream<Path>,
        stage: SecureDirectoryStream<Path>,
        staging: Path,
    ): SecureDirectoryStream<Path> {
        val name = Path.of(SKILLS_DIR)
        val found = attributesOf(claude, name)
        if (found != null && !found.isSymbolicLink && !found.isDirectory) throw IOException("$SKILLS_DIR in the Claude directory is not a folder")
        if (found == null || found.isSymbolicLink) {
            if (found != null) {
                claude.deleteFile(name)
                logger.info { "Replaced the link $SKILLS_DIR of a project's Claude directory with a folder of its own" }
            }
            val made = ".$SKILLS_DIR-${UUID.randomUUID()}"
            Files.createDirectory(staging.resolve(made))
            stage.move(Path.of(made), claude, name)
        }
        return claude.newDirectoryStream(name, LinkOption.NOFOLLOW_LINKS)
    }

    private fun sync(
        skills: SecureDirectoryStream<Path>,
        stage: SecureDirectoryStream<Path>,
        staging: Path,
        skillsPath: Path,
        wanted: Map<String, Path>,
        held: Set<String>,
    ) {
        val present = skills.mapNotNull { it.fileName?.toString() }.associateWith { attributesOf(skills, Path.of(it)) }
        for ((name, target) in wanted) {
            val found = present[name]
            when {
                found != null && found.isSymbolicLink && targetOf(skillsPath.resolve(name)) == target -> Unit
                found != null && !found.isSymbolicLink -> {
                    moveAside(skills, stage, staging, name)
                    logger.info { "Replaced $name in $skillsPath, which a session made, with the link to the skill of that name" }
                    place(skills, stage, staging, name, target)
                }
                else -> place(skills, stage, staging, name, target)
            }
        }
        for ((name, found) in present) {
            if (found?.isSymbolicLink == true && name !in wanted && name !in held) skills.deleteFile(Path.of(name))
        }
    }

    /** [name] in [skills] — not a link — moved into [staging] in one rename, then deleted there with no link followed. */
    private fun moveAside(
        skills: SecureDirectoryStream<Path>,
        stage: SecureDirectoryStream<Path>,
        staging: Path,
        name: String,
    ) {
        val aside = "replaced-${UUID.randomUUID()}"
        skills.move(Path.of(name), stage, Path.of(aside))
        if (!AgentFiles.deleteTree(staging.resolve(aside).toFile(), staging.toFile())) {
            logger.warn { "Could not delete all of $aside in $staging, what a session had put in a project's skills" }
        }
    }

    /** A link [name] to [target], made in [staging] and renamed into [skills] in one step, over a link of that name. */
    private fun place(
        skills: SecureDirectoryStream<Path>,
        stage: SecureDirectoryStream<Path>,
        staging: Path,
        name: String,
        target: Path,
    ) {
        val temp = "link-${UUID.randomUUID()}"
        try {
            Files.createSymbolicLink(staging.resolve(temp), target)
            stage.move(Path.of(temp), skills, Path.of(name))
        } finally {
            Files.deleteIfExists(staging.resolve(temp))
        }
    }

    private fun secure(dir: Path): SecureDirectoryStream<Path> {
        val stream = Files.newDirectoryStream(dir)
        if (stream is SecureDirectoryStream<Path>) return stream
        stream.close()
        throw IOException("the file system gives no secure access to $dir")
    }

    /** [name]'s attributes in [dir], a link as itself; null when there is none. */
    private fun attributesOf(
        dir: SecureDirectoryStream<Path>,
        name: Path,
    ): BasicFileAttributes? =
        try {
            dir.getFileAttributeView(name, BasicFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS).readAttributes()
        } catch (_: NoSuchFileException) {
            null
        }

    /** Where the link at [path] points; null when it is no link. A read only: what is written goes through the opened directories. */
    private fun targetOf(path: Path): Path? =
        try {
            Files.readSymbolicLink(path)
        } catch (_: IOException) {
            null
        }
}
