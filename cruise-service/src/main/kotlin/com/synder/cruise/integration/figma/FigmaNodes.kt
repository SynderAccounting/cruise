package com.synder.cruise.integration.figma

/** What one read returned: the file it came from, and the nodes asked for that existed. */
data class FigmaNodes(
    val fileName: String?,
    val version: String?,
    val nodes: List<FigmaNode>,
)
