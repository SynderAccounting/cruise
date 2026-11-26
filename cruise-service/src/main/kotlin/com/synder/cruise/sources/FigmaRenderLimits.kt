package com.synder.cruise.sources

/** Frames one render call asks for, and frames a task's prompt reads across every design it links. */
data class FigmaRenderLimits(
    val nodesPerCall: Int,
    val framesPerTask: Int,
) {
    internal fun toJson(): Map<String, Any> = linkedMapOf("nodesPerCall" to nodesPerCall, "framesPerTask" to framesPerTask)
}
