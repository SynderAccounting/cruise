package com.synder.cruise.delivery.process

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.shared.files.AgentFiles
import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.util.UUID
import org.springframework.stereotype.Component

/**
 * A project's own home, caches and temporary files, which every agent CLI the portal starts for a project gets in
 * place of the server's. Every project runs with:
 * - `HOME={root}/.home` and the XDG directories inside it;
 * - `npm_config_cache={root}/.home/.npm`;
 * - Maven's local repository `{root}/.home/.m2/repository` through `MAVEN_OPTS` (`-Dmaven.repo.local`), because a JVM
 *   takes `user.home` from the account, not from HOME;
 * - and `GRADLE_USER_HOME={root}/.gradle`.
 *
 * Codex and Gemini subscription logins live in HOME, so a project's own HOME has none until someone logs in there.
 *
 * Each run gets a temporary directory `{root}/.tmp/{run id}` ([openTemp]), deleted when the run is over, seen as
 * `TMPDIR`. The workspace janitor deletes what a crash left.
 *
 * Sessions write in the project's directory, so home and temporary directories are made and deleted with no link
 * followed ([AgentFiles]): a `.tmp` a session turned into a link to another project's directory is refused.
 */
@Component
class ProjectHome(
    private val settings: DeliverySettingsResolver,
) {
    fun root(): File = File(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, DEFAULT_BASE))

    /** The open project's home, made when missing. Throws [IllegalStateException] if it cannot be made. */
    fun ensure(): File = homeOf(root())

    fun openTemp(): File = openTempIn(root())

    /** Points [environment] at the open project's home and Gradle home, and [temp] as `TMPDIR`. */
    fun apply(
        environment: MutableMap<String, String>,
        temp: File,
    ) = applyAt(environment, root(), temp)

    companion object {
        const val HOME_DIR = ".home"

        const val TMP_DIR = ".tmp"

        const val GRADLE_HOME_DIR = ".gradle"

        const val TMPDIR = "TMPDIR"
        const val GRADLE_USER_HOME = "GRADLE_USER_HOME"

        private const val DEFAULT_BASE = "/opt/repos"

        /** A run's id: twelve hex digits, short for the Unix socket paths tools make under TMPDIR (108 bytes at most). */
        private const val RUN_ID_LENGTH = 12

        /** The home of the project at [root], made with no link followed ([AgentFiles]). Throws on failure. */
        fun homeOf(root: File): File {
            val home = File(root, HOME_DIR)
            try {
                AgentFiles.ensureDir(home, root)
            } catch (e: IOException) {
                throw IllegalStateException("Could not create the project's home $home: ${e.message}", e)
            }
            return home
        }

        fun openTempIn(root: File): File {
            try {
                val runs = AgentFiles.ensureDir(File(root, TMP_DIR), root)
                while (true) {
                    val dir =
                        File(
                            runs,
                            UUID
                                .randomUUID()
                                .toString()
                                .replace("-", "")
                                .take(RUN_ID_LENGTH),
                        )
                    try {
                        Files.createDirectory(dir.toPath())
                        return dir
                    } catch (_: FileAlreadyExistsException) {
                        // Taken: another id.
                    }
                }
            } catch (e: IOException) {
                throw IllegalStateException("Could not create a run's temporary directory under $root: ${e.message}", e)
            }
        }

        fun applyAt(
            environment: MutableMap<String, String>,
            root: File,
            temp: File,
        ) {
            environment[GRADLE_USER_HOME] = File(root, GRADLE_HOME_DIR).absolutePath
            homeEnvironment(homeOf(root), environment)
            environment[TMPDIR] = temp.absolutePath
        }

        /** What a project's [home] puts in [environment]; the Maven option is appended to any `MAVEN_OPTS` already there. */
        internal fun homeEnvironment(
            home: File,
            environment: MutableMap<String, String>,
        ) {
            val path = home.absolutePath
            environment["HOME"] = path
            environment["XDG_CONFIG_HOME"] = "$path/.config"
            environment["XDG_CACHE_HOME"] = "$path/.cache"
            environment["XDG_DATA_HOME"] = "$path/.local/share"
            environment["XDG_STATE_HOME"] = "$path/.local/state"
            environment["npm_config_cache"] = "$path/.npm"
            val repository = "-Dmaven.repo.local=$path/.m2/repository"
            environment["MAVEN_OPTS"] = listOfNotNull(environment["MAVEN_OPTS"]?.takeIf { it.isNotBlank() }, repository).joinToString(" ")
        }

        /** Deletes [dir] inside [root], never following a link ([AgentFiles.deleteTree]): a run could leave one to any directory. Never throws. */
        fun deleteTree(
            dir: File,
            root: File,
        ) {
            AgentFiles.deleteTree(dir, root)
        }
    }
}
