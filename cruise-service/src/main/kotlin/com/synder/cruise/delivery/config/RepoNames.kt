package com.synder.cruise.delivery.config

import java.io.File

/**
 * A repository as a project names it: one name, in the alphabet GitHub gives repository names — never a path. Every
 * directory the portal makes or opens for a repository is the project's root plus this name ([directory]). A name with a
 * separator or a `..` in it would take the portal's own git, and an agent session's working directory, out of the project
 * and into another project's clones. So a name is checked where it is saved ([RepoNamesSetting]) and again wherever one
 * becomes a directory: a row written before the check, or some other way, is not trusted.
 */
object RepoNames {
    private val NAME = Regex("^[A-Za-z0-9._][A-Za-z0-9._-]{0,99}$")

    /** How much of a refused name its refusal repeats. */
    private const val SHOWN = 60

    /** Whether [repo] is a repository's name: letters, digits, `.`, `_` and `-`, not starting with `-`, and neither `.` nor `..`. */
    fun isName(repo: String): Boolean = repo != "." && repo != ".." && NAME.matches(repo)

    /** What refusing [repo] says. */
    fun refusal(repo: String): String =
        "\"${repo.take(SHOWN)}\" is not a repository's name: letters, digits, '.', '_' and '-' only, and it does not start with '-'"

    /** [repo]'s directory under [root] — its direct child. Throws [IllegalArgumentException] for anything that is not a name. */
    fun directory(
        root: File,
        repo: String,
    ): File {
        require(isName(repo)) { refusal(repo) }
        return File(root, repo)
    }

    /** [repo]'s directory under [root] — its direct child. Throws [IllegalArgumentException] for anything that is not a name. */
    fun directory(
        root: String,
        repo: String,
    ): File = directory(File(root), repo)

    /** The repositories of the project of the work running now: the names its setting holds, and nothing in it that is not a name. */
    fun configured(settings: DeliverySettingsResolver): List<String> =
        settings.getList(DeliverySettingKeys.TARGET_REPOS, emptyList()).filter(::isName)
}
