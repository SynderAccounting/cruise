package com.synder.cruise.sources.collector

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** A Figma link as screens — the analyst agent's `figma.board`: a board's screens in reading order, its loose texts as notes. */
class FigmaBoardsTest {
    private val mapper = ObjectMapper()

    private fun node(
        id: String,
        type: String,
        x: Int = 0,
        y: Int = 0,
        children: String = "",
        extra: String = "",
    ) = """{"id": "$id", "type": "$type", "absoluteBoundingBox": {"x": $x, "y": $y}, "children": [$children]$extra}"""

    private fun ids(nodes: List<JsonNode>) = nodes.map { it["id"].asText() }

    @Test
    fun `a page is read as its screens, top to bottom and left to right, sections included`() {
        val section =
            node(
                "s",
                "SECTION",
                x = 0,
                y = 500,
                children = listOf(node("s1", "FRAME", x = 300, y = 500), node("s2", "FRAME", x = 0, y = 500)).joinToString(","),
            )
        val page =
            node(
                "page",
                "CANVAS",
                children =
                    listOf(
                        node("b", "FRAME", x = 400, y = 0),
                        node("a", "FRAME", x = 0, y = 0),
                        section,
                        node("note", "TEXT", x = 900, y = 0, extra = ""","characters": "Flow: a then b""""),
                        node("deco", "RECTANGLE", x = 900, y = 100),
                    ).joinToString(","),
            )

        val split = FigmaBoards.split(listOf(mapper.readTree(page)))

        assertThat(ids(split.screens)).containsExactly("a", "b", "s2", "s1")
        assertThat(ids(split.notes)).containsExactly("note")
    }

    @Test
    fun `a linked frame is one screen, and hidden layers are no screens`() {
        val frame = mapper.readTree(node("f", "FRAME", children = node("x", "FRAME")))
        val hidden = mapper.readTree(node("page", "CANVAS", children = node("h", "FRAME", extra = ""","visible": false""")))

        assertThat(ids(FigmaBoards.split(listOf(frame)).screens)).containsExactly("f")
        assertThat(ids(FigmaBoards.split(listOf(hidden)).screens)).containsExactly("page")
    }
}
