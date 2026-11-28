package com.synder.cruise.delivery.service

/**
 * A design the portal already read, kept as what the prompt needs and nothing else: the outline text,
 * the names, and the version that keys the rendered PNGs. Not the node trees — a frame's JSON runs to
 * megabytes, and holding it for the cache's lifetime would trade an API budget problem for a memory one.
 */
internal data class CachedDesign(
    val fileName: String?,
    val version: String?,
    val frames: List<CachedFrame>,
)
