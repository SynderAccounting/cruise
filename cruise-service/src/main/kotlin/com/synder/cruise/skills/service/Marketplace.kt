package com.synder.cruise.skills.service

/**
 * A Claude Code plugin marketplace as its repository's `.claude-plugin/marketplace.json` lists it ([MarketplaceFile]): its
 * [name] and its [plugins], each by name.
 */
data class Marketplace(
    val name: String,
    val plugins: List<MarketplaceEntry>,
) {
    /** The plugin called [name]; null when the marketplace lists none of that name. */
    fun plugin(name: String): MarketplaceEntry? = plugins.firstOrNull { it.name == name }
}
