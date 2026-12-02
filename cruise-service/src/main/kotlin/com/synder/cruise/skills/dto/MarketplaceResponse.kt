package com.synder.cruise.skills.dto

/**
 * A Claude Code plugin marketplace as its repository lists it: the repository's address as Cruise keeps it ([url]), the
 * marketplace's [name], the [commit] read, and its [plugins].
 */
data class MarketplaceResponse(
    val url: String,
    val name: String,
    val commit: String,
    val plugins: List<MarketplacePluginResponse>,
)
