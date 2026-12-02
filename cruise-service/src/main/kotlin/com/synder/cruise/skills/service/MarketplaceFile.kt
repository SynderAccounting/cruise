package com.synder.cruise.skills.service

import java.nio.file.Path
import tools.jackson.databind.JsonNode

/**
 * A Claude Code plugin marketplace read from its repository's `.claude-plugin/marketplace.json` ([PATH], 1 MB at most): its
 * `name`, and its `plugins`, each with a `name` and a `source` ([PluginSources]) and, as it may, a `description`, a
 * `version` and the parts of the plugin it names ([PluginComponents]). A key it does not know is passed over, and so is an
 * entry with no name of text; of two entries of one name, the first is the plugin.
 */
object MarketplaceFile {
    const val PATH = ".claude-plugin/marketplace.json"

    /** The longest name of a plugin or a marketplace kept. */
    const val MAX_NAME = 120

    private const val MAX_VERSION = 60

    /**
     * The marketplace whose repository is at [root], called [fallbackName] when its file names it nothing. Throws
     * [CollectionProblem] when it is none.
     */
    fun read(
        root: Path,
        fallbackName: String,
    ): Marketplace {
        val json =
            JsonFiles.read(root, PATH)
                ?: throw CollectionProblem("The repository holds no $PATH: it is no Claude Code plugin marketplace")
        val plugins = json.get("plugins")?.takeIf { it.isArray } ?: throw CollectionProblem("$PATH lists no plugins: it holds no plugins array")
        val pluginRoot = JsonFiles.text(json.path("metadata").get("pluginRoot"))
        val entries = plugins.values().mapNotNull { entryOf(it, pluginRoot) }.distinctBy { it.name }
        return Marketplace(JsonFiles.text(json.get("name"), MAX_NAME) ?: fallbackName, entries)
    }

    private fun entryOf(
        node: JsonNode,
        pluginRoot: String?,
    ): MarketplaceEntry? {
        if (!node.isObject) return null
        val name = JsonFiles.text(node.get("name"), MAX_NAME + 1)?.takeIf { it.length <= MAX_NAME } ?: return null
        return MarketplaceEntry(
            name = name,
            description = JsonFiles.text(node.get("description")),
            version = JsonFiles.text(node.get("version"), MAX_VERSION),
            origin = PluginSources.originOf(node.get("source"), pluginRoot),
            components = PluginComponents.of(node),
        )
    }
}
