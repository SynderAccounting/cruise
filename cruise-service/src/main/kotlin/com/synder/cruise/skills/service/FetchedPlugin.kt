package com.synder.cruise.skills.service

import com.synder.cruise.skills.dto.LeftOutResponse

/**
 * What a fetched Claude Code plugin holds besides its skills' files: its [name] in its marketplace, the folders of it that
 * hold its skills ([skillFolders], from its root; "" for the root), and what of it is not installed ([leftOut]).
 */
data class FetchedPlugin(
    val name: String,
    val skillFolders: List<String>,
    val leftOut: LeftOutResponse,
)
