package com.synder.cruise.integration.figma

/** A design somebody linked: which file, and which frame inside it if they said. */
data class FigmaRef(
    val fileKey: String,
    /** API form, `1:23`. Null when the link points at the file as a whole. */
    val nodeId: String?,
    val url: String,
)
