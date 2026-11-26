package com.synder.cruise.sources

import com.synder.cruise.sources.render.JsonLimits

/** How much of an answer a source's file shows, and how long the file may run. */
data class RenderLimits(
    val stringChars: Int,
    val listItems: Int,
    val fileChars: Int,
    val labelKeys: List<String>,
) {
    fun json(): JsonLimits = JsonLimits(stringChars, listItems, labelKeys)

    internal fun toJson(): Map<String, Any> =
        linkedMapOf("stringChars" to stringChars, "listItems" to listItems, "fileChars" to fileChars, "labelKeys" to labelKeys)
}
