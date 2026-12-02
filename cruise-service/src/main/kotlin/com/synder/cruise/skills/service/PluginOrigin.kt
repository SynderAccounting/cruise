package com.synder.cruise.skills.service

/**
 * Where a marketplace's plugin has its files, as its entry's `source` says: a folder of the marketplace's own repository
 * ([InRepository]), a public GitHub repository — a folder of it, a branch, tag or commit of it ([OnGitHub]) — or somewhere
 * Cruise does not install from ([Refused]), with why. [words] say where, as the marketplace's page shows it.
 */
sealed interface PluginOrigin {
    val words: String

    /** The marketplace repository's folder [path] ("" for its root), at the commit the marketplace was read at. */
    data class InRepository(
        val path: String,
    ) : PluginOrigin {
        override val words: String get() = "in this repository: ${path.ifEmpty { "its root" }}"
    }

    /** [repository]'s folder [path] ("" for its root), at its default branch or at what [pin] names. */
    data class OnGitHub(
        val repository: GitHubSkillRepository,
        val pin: GitPin?,
        val path: String,
    ) : PluginOrigin {
        override val words: String
            get() =
                listOfNotNull(
                    "github.com/${repository.owner}/${repository.repo}${if (path.isEmpty()) "" else ": $path"}",
                    pin?.words,
                ).joinToString(" ")
    }

    /** A source Cruise does not install, and [reason] why. */
    data class Refused(
        override val words: String,
        val reason: String,
    ) : PluginOrigin

    companion object {
        /** Why a plugin of npm, an archive, a command or another host than GitHub is not installed. */
        const val GITHUB_ONLY = "Cruise installs plugins from public GitHub repositories only"
    }
}
