package com.synder.cruise.skills.dto

/**
 * Read the skills of a Claude Code plugin, installing nothing: the marketplace's [url], the [plugin]'s name in it, and the
 * collection's [name] — the plugin's when left out.
 */
data class PreviewPluginRequest(
    val url: String? = null,
    val plugin: String? = null,
    val name: String? = null,
)
