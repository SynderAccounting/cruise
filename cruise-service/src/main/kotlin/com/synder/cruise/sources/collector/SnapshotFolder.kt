package com.synder.cruise.sources.collector

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.shared.files.AgentFiles
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import org.springframework.stereotype.Component

/**
 * Where a task's snapshots lie on disk: `{delivery.repos-base-path}/.sources/<KEY>/snap-<N>/` — beside the worktrees and
 * the phase documents, inside no repository, so `git clean` and the workspace janitor never reach it. Only the collector
 * writes here, and everything read from it goes through [resolve], which answers nothing outside the snapshot.
 */
@Component
class SnapshotFolder(
    private val settings: DeliverySettingsResolver,
) {
    fun root(): Path = project().toPath().resolve(ROOT)

    /**
     * The project's directory the snapshots are in. Sessions write in that tree, so nothing here is read, written, listed
     * or deleted through a link below it ([AgentFiles]): a link a session left in a snapshot is never served nor followed.
     */
    private fun project(): File = File(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos"))

    /** A task's folder: only an issue key names one, so no key can point anywhere else. */
    fun taskDir(issueKey: String): Path {
        require(KEY.matches(issueKey)) { "'$issueKey' is not an issue key" }
        return root().resolve(issueKey)
    }

    fun of(
        issueKey: String,
        number: Int,
    ): Path = taskDir(issueKey).resolve("snap-$number")

    /** The snapshot's folder, empty: whatever a collection the portal lost left in it is gone. */
    fun fresh(
        issueKey: String,
        number: Int,
    ): Path {
        val dir = of(issueKey, number)
        AgentFiles.deleteTree(dir.toFile(), project())
        AgentFiles.ensureDir(dir.toFile(), project())
        return dir
    }

    /** Writes [text] at [relative] inside [dir], making its folders; answers [relative]. */
    fun writeText(
        dir: Path,
        relative: String,
        text: String,
    ): String {
        val target = inside(dir, relative)
        AgentFiles.writeText(target.toFile(), project(), text)
        return relative
    }

    /** Streams [input] to [relative] inside [dir], refusing past [maxBytes] ([TooLarge]); answers the bytes written. */
    fun copy(
        dir: Path,
        relative: String,
        input: InputStream,
        maxBytes: Long,
    ): Long {
        val target = inside(dir, relative)
        AgentFiles.ensureDir(target.parent.toFile(), project())
        return copyCapped(input, target, maxBytes)
    }

    /** Where [relative] would be written inside [dir]; refuses anything outside it. */
    fun target(
        dir: Path,
        relative: String,
    ): Path = inside(dir, relative).also { AgentFiles.ensureDir(it.parent.toFile(), project()) }

    /** The file at [relative] inside [dir] — null for anything outside it, a folder, or nothing there. */
    fun resolve(
        dir: Path,
        relative: String,
    ): Path? = runCatching { inside(dir, relative) }.getOrNull()?.takeIf { AgentFiles.isFile(it.toFile(), project()) }

    fun delete(
        issueKey: String,
        number: Int,
    ) = AgentFiles.deleteTree(of(issueKey, number).toFile(), project())

    fun deleteTask(issueKey: String) = AgentFiles.deleteTree(taskDir(issueKey).toFile(), project())

    /** The issue keys that have a folder here. */
    fun keys(): List<String> = folders(root()).filter { KEY.matches(it) }

    /** The snapshot numbers [issueKey] has a folder for. */
    fun numbers(issueKey: String): List<Int> =
        folders(taskDir(issueKey)).mapNotNull { name -> SNAP.matchEntire(name)?.let { it.groupValues[1].toInt() } }

    private fun folders(dir: Path): List<String> = AgentFiles.list(dir.toFile(), project()).filter(AgentFiles::isDirectory).map { it.name }

    private fun inside(
        dir: Path,
        relative: String,
    ): Path {
        val base = dir.toAbsolutePath().normalize()
        require(relative.isNotBlank() && !Path.of(relative).isAbsolute) { "'$relative' is not a path inside the snapshot" }
        val target = base.resolve(relative).normalize()
        require(target.startsWith(base) && target != base) { "'$relative' is outside the snapshot" }
        return target
    }

    companion object {
        const val ROOT = ".sources"
        private val KEY = Regex("""[A-Z][A-Z0-9_]*-\d+""")
        private val SNAP = Regex("""snap-(\d+)""")
        private val UNSAFE = Regex("""[\\/:*?"<>|\x00-\x1f]""")

        /** [name] as a file name: its last part, without what a file system refuses; [fallback] when nothing usable is left. */
        fun safeName(
            name: String?,
            fallback: String,
        ): String {
            val safe = UNSAFE.replace(name.orEmpty().substringAfterLast('/').trim(), "_")
            return if (safe.isEmpty() || safe == "." || safe == "..") fallback else safe
        }
    }
}

private const val COPY_BUFFER = 64 * 1024

/** Copies [input] to [target], refusing past [maxBytes] ([TooLarge]): a refused or failed copy leaves no file behind. */
internal fun copyCapped(
    input: InputStream,
    target: Path,
    maxBytes: Long,
): Long {
    var total = 0L
    try {
        // Never through a link at [target]: the snapshot is in a tree sessions write in.
        Files
            .newOutputStream(
                target,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS,
            ).use { out ->
                val buffer = ByteArray(COPY_BUFFER)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > maxBytes) throw TooLarge(maxBytes)
                    out.write(buffer, 0, read)
                }
            }
        return total
    } catch (e: IOException) {
        Files.deleteIfExists(target)
        throw e
    } catch (e: RuntimeException) {
        Files.deleteIfExists(target)
        throw e
    }
}
