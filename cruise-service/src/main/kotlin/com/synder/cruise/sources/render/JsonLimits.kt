package com.synder.cruise.sources.render

/** How much of an answer a page shows: one value's characters, one list's items, and the keys that name a record. */
data class JsonLimits(
    val stringChars: Int,
    val listItems: Int,
    /** The keys whose value names a record in a list of blocks — the first one present wins, then `type`, then `id`. */
    val labelKeys: List<String>,
)
