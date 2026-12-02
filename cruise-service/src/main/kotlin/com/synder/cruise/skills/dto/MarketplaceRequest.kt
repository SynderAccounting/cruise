package com.synder.cruise.skills.dto

/** Read the Claude Code plugin marketplace of a public GitHub repository, installing nothing: its [url]. */
data class MarketplaceRequest(
    val url: String? = null,
)
