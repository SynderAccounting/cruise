package com.synder.cruise.skills.dto

/**
 * A plugin a marketplace lists: its [name], [description] and [version] as the marketplace gives them, where its files are
 * in plain words ([source] — "in this repository: plugins/x", "github.com/<owner>/<repository>"), and whether Cruise
 * installs it; when it does not, [reason] says why.
 */
data class MarketplacePluginResponse(
    val name: String,
    val description: String?,
    val version: String?,
    val source: String,
    val installable: Boolean,
    val reason: String?,
)
