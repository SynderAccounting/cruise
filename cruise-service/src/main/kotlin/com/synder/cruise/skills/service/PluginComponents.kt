package com.synder.cruise.skills.service

import tools.jackson.databind.JsonNode

/**
 * What a plugin's manifest — its `.claude-plugin/plugin.json`, or its marketplace entry — names besides the folders a
 * plugin has by default: more [skills] folders, which are installed, and the parts that never are, only counted ([commands],
 * [agents], [hooks], MCP servers declared in it ([mcpServers]) or in files it names ([mcpFiles]), and [other] parts by
 * what they are). Each path is as written: it is checked when it is read ([ManifestPaths]).
 */
data class PluginComponents(
    val skills: List<String> = emptyList(),
    val commands: List<String> = emptyList(),
    val agents: List<String> = emptyList(),
    val hooks: Boolean = false,
    val mcpServers: Set<String> = emptySet(),
    val mcpFiles: List<String> = emptyList(),
    val other: Set<String> = emptySet(),
) {
    /** Both manifests' parts: a plugin's own and its marketplace entry's add up. */
    operator fun plus(more: PluginComponents) =
        PluginComponents(
            skills = (skills + more.skills).distinct(),
            commands = (commands + more.commands).distinct(),
            agents = (agents + more.agents).distinct(),
            hooks = hooks || more.hooks,
            mcpServers = mcpServers + more.mcpServers,
            mcpFiles = (mcpFiles + more.mcpFiles).distinct(),
            other = other + more.other,
        )

    companion object {
        val NONE = PluginComponents()

        /** The parts other than these a plugin may have, by their manifest key and as the preview names them. */
        val OTHER_KEYS = linkedMapOf("lspServers" to "LSP servers", "outputStyles" to "output styles", "themes" to "themes", "monitors" to "monitors")

        /** The parts [manifest] names; a key it does not know is no part. */
        fun of(manifest: JsonNode): PluginComponents {
            if (!manifest.isObject) return NONE
            val mcp = manifest.get("mcpServers")
            return PluginComponents(
                skills = JsonFiles.texts(manifest.get("skills")),
                commands = JsonFiles.texts(manifest.get("commands")),
                agents = JsonFiles.texts(manifest.get("agents")),
                hooks = JsonFiles.given(manifest.get("hooks")),
                mcpServers = mcp?.takeIf { it.isObject }?.let(::serversIn).orEmpty(),
                mcpFiles = JsonFiles.texts(mcp),
                other = OTHER_KEYS.filterKeys { JsonFiles.given(manifest.get(it)) }.values.toSet(),
            )
        }

        /** The servers an MCP configuration declares: the keys of its `mcpServers`, or its own keys when it has none. */
        fun serversIn(configuration: JsonNode): Set<String> {
            if (!configuration.isObject) return emptySet()
            val servers = configuration.get("mcpServers")?.takeIf { it.isObject } ?: configuration
            return servers.propertyNames().toSet()
        }
    }
}
