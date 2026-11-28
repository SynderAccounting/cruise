package com.synder.cruise.sources

/** What a snapshot takes from Figma: how many links, how many screens of each, and how many screens one render call asks for. */
data class CollectorFigmaLimits(
    val links: Int,
    val screensPerLink: Int,
    val screensPerRender: Int,
) {
    internal fun toJson(): Map<String, Any> =
        linkedMapOf("links" to links, "screensPerLink" to screensPerLink, "screensPerRender" to screensPerRender)
}
