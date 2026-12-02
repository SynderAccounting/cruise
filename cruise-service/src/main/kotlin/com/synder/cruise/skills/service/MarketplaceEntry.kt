package com.synder.cruise.skills.service

/**
 * A plugin a marketplace lists: its [name], [description] and [version] as the marketplace gives them, where its files are
 * ([origin]), and the parts the entry names besides a plugin's default folders ([components]).
 */
data class MarketplaceEntry(
    val name: String,
    val description: String?,
    val version: String?,
    val origin: PluginOrigin,
    val components: PluginComponents,
)
