package com.synder.cruise.integration.figma

import com.fasterxml.jackson.databind.JsonNode
import com.synder.cruise.sources.OutlineLimits
import kotlin.math.roundToInt

/**
 * Turns a Figma node tree into text somebody can implement from.
 *
 * The render that travels beside this shows what the design looks like; this says what it *is*. A picture
 * tells an agent the button is blue, and it will pick a blue. The tree says `#1D4ED8`, 44 pixels tall,
 * 12 of gap, component `Button/Primary`, label "Save changes" — which is the difference between a screen
 * that resembles the mock-up and one that matches it.
 *
 * Deliberately lossy. A frame's full JSON runs to megabytes of vectors and effects that no prompt can
 * carry and no reader would use; what survives is geometry, colour, text and the names people chose,
 * because the names are how a designer says which component this is meant to be.
 *
 * How deep and how long is `sources.figma`'s outline setting: past a depth the outline stops being an aid — deep trees
 * are decoration, not structure — and the line cap guards against a frame with a thousand children eating the prompt.
 */
object FigmaExtract {
    fun describe(
        node: FigmaNode,
        limits: OutlineLimits,
    ): String {
        val lines = mutableListOf<String>()
        walk(node.tree, depth = 0, lines = lines, limits = limits)
        val body = lines.take(limits.maxLines)
        val cut = lines.size - body.size
        return buildString {
            body.forEach { appendLine(it) }
            if (cut > 0) appendLine("  … $cut more layers not listed")
        }.trimEnd()
    }

    private fun walk(
        node: JsonNode,
        depth: Int,
        lines: MutableList<String>,
        limits: OutlineLimits,
    ) {
        if (depth > limits.maxDepth || lines.size > limits.maxLines) return
        if (node["visible"]?.asBoolean(true) == false) return
        lines += line(node, depth)
        node["children"]?.forEach { walk(it, depth + 1, lines, limits) }
    }

    private fun line(
        node: JsonNode,
        depth: Int,
    ): String {
        val indent = "  ".repeat(depth)
        val type = node["type"]?.asText() ?: "NODE"
        val name = node["name"]?.asText().orEmpty()
        val parts = mutableListOf<String>()
        size(node)?.let { parts += it }
        fills(node)?.let { parts += it }
        layout(node)?.let { parts += it }
        node["cornerRadius"]?.takeUnless { it.isNull }?.let { parts += "radius ${it.asDouble().roundToInt()}" }
        val text =
            node["characters"]
                ?.asText()
                ?.takeIf { it.isNotBlank() }
                ?.let { " \"${it.replace("\n", " ⏎ ").trim()}\"" }
                .orEmpty()
        val detail = if (parts.isEmpty()) "" else " — ${parts.joinToString(", ")}"
        return "$indent$type $name$text$detail".trimEnd()
    }

    private fun size(node: JsonNode): String? {
        val box = node["absoluteBoundingBox"]?.takeUnless { it.isNull } ?: return null
        val w = box["width"]?.asDouble()?.roundToInt() ?: return null
        val h = box["height"]?.asDouble()?.roundToInt() ?: return null
        return "${w}x$h"
    }

    /** The first solid fill, as hex — the colour a developer would type. Gradients are named, not decoded. */
    private fun fills(node: JsonNode): String? {
        val fills = node["fills"]?.takeIf { it.isArray } ?: return null
        val fill = fills.firstOrNull { it["visible"]?.asBoolean(true) != false } ?: return null
        return when (fill["type"]?.asText()) {
            "SOLID" -> fill["color"]?.let { "fill ${hex(it)}" }
            null -> null
            else -> "fill ${fill["type"]?.asText()?.lowercase()?.replace('_', ' ')}"
        }
    }

    /** Auto-layout, which is the part a developer reproduces as flex or grid. */
    private fun layout(node: JsonNode): String? {
        val mode = node["layoutMode"]?.asText()?.takeIf { it != "NONE" } ?: return null
        val gap = node["itemSpacing"]?.asDouble()?.roundToInt()
        val padding =
            listOf("paddingTop", "paddingRight", "paddingBottom", "paddingLeft")
                .map { node[it]?.asDouble()?.roundToInt() ?: 0 }
        val direction = if (mode == "HORIZONTAL") "row" else "column"
        val pad = if (padding.any { it != 0 }) ", padding ${padding.joinToString("/")}" else ""
        return "$direction${gap?.let { ", gap $it" } ?: ""}$pad"
    }

    private fun hex(color: JsonNode): String {
        fun channel(name: String): Int = ((color[name]?.asDouble() ?: 0.0) * 255).roundToInt().coerceIn(0, 255)
        val alpha = color["a"]?.asDouble() ?: 1.0
        val rgb = "#%02X%02X%02X".format(channel("r"), channel("g"), channel("b"))
        return if (alpha >= 0.999) rgb else "$rgb @ ${(alpha * 100).roundToInt()}%"
    }
}
