package com.synder.cruise.sources.collector

import com.fasterxml.jackson.databind.JsonNode

/**
 * What a Figma link points at, as screens — a port of the analyst agent's `figma.board`. A section or a page is a board:
 * the screens on it are read one by one, because one picture of a dozen screens is too small to read and one outline of
 * them runs out of lines on the first two. What a board holds as a screen is a frame, a component or an instance; texts
 * placed beside the screens are notes. Figma's node types are its protocol, not a fact about one company's designs.
 */
object FigmaBoards {
    private val SCREENS = setOf("FRAME", "COMPONENT", "COMPONENT_SET", "INSTANCE")
    private val BOARDS = setOf("CANVAS", "SECTION")

    /** A board's screens and the texts beside them, in reading order. */
    data class Split(
        val screens: List<JsonNode>,
        val notes: List<JsonNode>,
    )

    /**
     * Reads [nodes] — what a link points at — as screens: a board is read as the screens on it, top to bottom and left to
     * right, and a board inside it the same way. Anything else, and a board with no screens on it, is a screen itself.
     */
    fun split(nodes: List<JsonNode>): Split {
        val screens = mutableListOf<JsonNode>()
        val notes = mutableListOf<JsonNode>()

        fun visit(
            node: JsonNode,
            onBoard: Boolean,
        ) {
            if (!visible(node)) return
            val kind = node.path("type").asText()
            val children = node.path("children").filter { visible(it) }
            when {
                kind in BOARDS && children.any { it.path("type").asText() in SCREENS + BOARDS } ->
                    children.sortedWith(compareBy({ it.position().first }, { it.position().second })).forEach { visit(it, onBoard = true) }
                !onBoard || kind in SCREENS + BOARDS -> screens.add(node)
                hasText(node) -> notes.add(node)
            }
        }
        nodes.forEach { visit(it, onBoard = false) }
        return Split(screens, notes)
    }

    private fun visible(node: JsonNode): Boolean = node.path("visible").asBoolean(true)

    private fun hasText(node: JsonNode): Boolean =
        node.path("characters").asText().isNotBlank() || node.path("children").any { visible(it) && hasText(it) }

    /** Where the node sits: (y, x) — reading order is rows first. */
    private fun JsonNode.position(): Pair<Double, Double> {
        val box = path("absoluteBoundingBox")
        return box.path("y").asDouble(0.0) to box.path("x").asDouble(0.0)
    }
}
