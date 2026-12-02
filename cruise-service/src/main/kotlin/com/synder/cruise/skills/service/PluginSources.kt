package com.synder.cruise.skills.service

import tools.jackson.databind.JsonNode

/**
 * Where a marketplace entry's `source` puts its plugin ([PluginOrigin]). A path is a folder of the marketplace's repository:
 * `./plugins/x`, or a bare name under the marketplace's plugin root. An object names a repository: `github` with `repo`
 * (owner/repository), `url`, or `git-subdir` with `url` and `path`, each with an optional `ref` and `sha` — the commit wins.
 * Only a public GitHub repository is installed; npm, an archive, a command or another host is refused, saying why.
 */
object PluginSources {
    private const val SHOWN = 200
    private val CREDENTIALS = Regex("://[^/@\\s]+@")

    /** Where [source] puts its plugin, a bare name resolved under [pluginRoot] (the marketplace's `metadata.pluginRoot`). */
    fun originOf(
        source: JsonNode?,
        pluginRoot: String?,
    ): PluginOrigin =
        when {
            source == null || source.isNull || source.isMissingNode -> PluginOrigin.Refused("no source", "Its entry names no source")
            source.isString -> inRepository(source.stringValue(), pluginRoot)
            source.isObject -> elsewhere(source)
            else -> PluginOrigin.Refused("an unknown source", "Its source is neither a path nor a repository")
        }

    private fun inRepository(
        text: String,
        pluginRoot: String?,
    ): PluginOrigin {
        val bare = !text.trim().startsWith("./") && text.trim() != "."
        val base = if (bare && pluginRoot != null) ManifestPaths.inside(pluginRoot, bare = true) else ""
        val path = ManifestPaths.inside(text, bare = true)
        if (base == null || path == null) {
            return PluginOrigin.Refused(text.trim().take(SHOWN), "Its source's path is not a folder of the marketplace's own")
        }
        return PluginOrigin.InRepository(listOf(base, path).filter { it.isNotEmpty() }.joinToString("/"))
    }

    private fun elsewhere(source: JsonNode): PluginOrigin {
        val kind = JsonFiles.text(source.get("source"), SHOWN)
        val url = JsonFiles.text(source.get("url"), SHOWN)?.replace(CREDENTIALS, "://")
        val pin =
            try {
                GitPin.of(JsonFiles.text(source.get("ref"), SHOWN), JsonFiles.text(source.get("sha"), SHOWN))
            } catch (e: IllegalArgumentException) {
                return PluginOrigin.Refused(url ?: kind ?: "a repository", "Its source cannot be read: ${e.message}")
            }
        return when (kind) {
            "github" -> {
                val repo = JsonFiles.text(source.get("repo"), SHOWN)
                val repository =
                    repo?.let { GitHubSkillRepository.parse("https://github.com/$it") }
                        ?: return PluginOrigin.Refused(repo ?: "github", "Its source names no GitHub repository as owner/repository")
                PluginOrigin.OnGitHub(repository, pin, "")
            }
            "url", "git-subdir" -> onGitHub(url, pin, if (kind == "url") null else JsonFiles.text(source.get("path"), SHOWN))
            "npm" -> PluginOrigin.Refused("npm: ${JsonFiles.text(source.get("package"), SHOWN) ?: "a package"}", PluginOrigin.GITHUB_ONLY)
            "archive" -> PluginOrigin.Refused(listOfNotNull("an archive", url).joinToString(": "), PluginOrigin.GITHUB_ONLY)
            "command" -> PluginOrigin.Refused("a command", PluginOrigin.GITHUB_ONLY)
            else -> PluginOrigin.Refused(kind ?: "an unknown source", "Its source is of a kind Cruise does not know: ${kind ?: "none"}")
        }
    }

    /** The plugin in folder [path] ("" for the root, null for none named) of the repository at [url], when it is a public GitHub repository's. */
    private fun onGitHub(
        url: String?,
        pin: GitPin?,
        path: String?,
    ): PluginOrigin {
        val shown = url?.substringAfter("://") ?: "no address"
        val repository = url?.let(GitHubSkillRepository::parse) ?: return PluginOrigin.Refused(shown, PluginOrigin.GITHUB_ONLY)
        val folder =
            (if (path == null) "" else ManifestPaths.inside(path, bare = true))
                ?: return PluginOrigin.Refused(shown, "Its source's path is not a folder of the repository's own")
        return PluginOrigin.OnGitHub(repository, pin, folder)
    }
}
