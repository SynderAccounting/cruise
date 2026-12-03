package com.synder.cruise.sources

import com.fasterxml.jackson.databind.ObjectMapper

/** Where the portal reads Figma, at what pace, and how much of a design it takes. The token is `FIGMA_TOKEN`. */
data class FigmaSourceConfig(
    val apiUrl: String,
    val pace: FigmaPace,
    val render: FigmaRenderLimits,
    val outline: OutlineLimits,
    val cache: DesignCacheLimits,
) {
    internal fun toJson(): Map<String, Any> =
        linkedMapOf(
            "apiUrl" to apiUrl,
            "pace" to pace.toJson(),
            "render" to render.toJson(),
            "outline" to outline.toJson(),
            "cache" to cache.toJson(),
        )

    internal companion object {
        fun parse(
            json: String,
            mapper: ObjectMapper,
        ): FigmaSourceConfig =
            ConfigReader.read(SourceSettingKeys.FIGMA, json, mapper) {
                FigmaSourceConfig(
                    apiUrl = url("apiUrl"),
                    pace =
                        obj("pace") {
                            val intervalMs = long("intervalMs", 0L..600_000L)
                            FigmaPace(
                                intervalMs = intervalMs,
                                retries = int("retries", 0..10),
                                maxRetryWaitMs = long("maxRetryWaitMs", 0L..3_600_000L),
                                defaultRetryWaitMs = long("defaultRetryWaitMs", 0L..600_000L),
                                // At least one interval: the read next in line waits that long for its turn.
                                maxQueueWaitMs = optional("maxQueueWaitMs") { long(it, intervalMs..FigmaPace.MAX_QUEUE_WAIT_MS) },
                            )
                        },
                    render =
                        obj("render") {
                            FigmaRenderLimits(
                                nodesPerCall = int("nodesPerCall", 1..50),
                                framesPerTask = int("framesPerTask", 0..50),
                            )
                        },
                    outline =
                        obj("outline") {
                            OutlineLimits(
                                maxDepth = int("maxDepth", 1..20),
                                maxLines = int("maxLines", 10..2_000),
                            )
                        },
                    cache =
                        obj("cache") {
                            DesignCacheLimits(
                                ttlMinutes = int("ttlMinutes", 0..1_440),
                                maxEntries = int("maxEntries", 1..10_000),
                            )
                        },
                )
            }
    }
}
