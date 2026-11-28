package com.synder.cruise.sources.render

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Atlassian Document Format — Jira's rich text — as markdown, without losing anything. A port of the analyst agent's
 * `adf.py` (branch `analyst-ext-agent`), so the two snapshots of one ticket read the same.
 *
 * A converter that drops the node types it does not know drops their whole subtree with them — in one issue that silently
 * ate three collapsed blocks holding the decisive request and response, and 13 link targets. So collapsed blocks stay
 * visible, link targets are kept, and an unknown node is rendered from its children, never dropped; its type is collected
 * in [unknown] so the caller can say which ones were rendered that way.
 *
 * [headingOffset] pushes the document's headings below the section they are rendered in; [mediaLink] maps a media
 * node's attributes to its file name and the path of the saved attachment, or null when nothing is saved.
 */
class AdfMarkdown(
    private val headingOffset: Int = 0,
    private val mediaLink: (JsonNode) -> Pair<String, String>? = { null },
) {
    /** The node types met that this renderer does not know — rendered from their children. */
    val unknown: MutableSet<String> = sortedSetOf()

    private var offset = headingOffset

    /** [doc] as markdown; [headingOffset] overrides the renderer's own for this document only. */
    fun render(
        doc: JsonNode?,
        headingOffset: Int? = null,
    ): String {
        if (doc == null || doc.isNull || doc.isMissingNode) return ""
        if (doc.isTextual) return doc.asText().trim()
        val saved = offset
        offset = headingOffset ?: offset
        try {
            val nodes = if (doc.type() == "doc") doc.children() else listOf(doc)
            return join(nodes).trim()
        } finally {
            offset = saved
        }
    }

    // ── blocks ──────────────────────────────────────────────────────────────

    private fun join(
        nodes: List<JsonNode>,
        separator: String = "\n\n",
    ): String = nodes.map { block(it) }.filter { it.isNotBlank() }.joinToString(separator)

    private fun block(node: JsonNode): String {
        val kind = node.type()
        val attrs = node.attrs()
        return when (kind) {
            in INLINE -> inline(node)
            "paragraph" -> inlines(node)
            "heading" -> "#".repeat(minOf(MAX_HEADING, (attrs.int("level") ?: 1) + offset)) + " " + inlines(node)
            "bulletList", "orderedList" -> list(node, ordered = kind == "orderedList")
            "taskList" -> node.children().joinToString("\n") { task(it) }
            "codeBlock" -> "```${attrs.text("language").orEmpty()}\n${node.children().joinToString("") { it.text("text").orEmpty() }}\n```"
            "blockquote" -> quote(join(node.children()))
            "panel" -> quote("**${attrs.text("panelType") ?: "info"}:** " + join(node.children()))
            // Collapsed in Jira, which is exactly where support pastes logs and payloads — shown here.
            "expand", "nestedExpand" -> quote("**Collapsed block: ${attrs.text("title") ?: "untitled"}**\n\n" + join(node.children()))
            "table" -> table(node)
            "rule" -> "---"
            "mediaSingle", "mediaGroup" -> join(node.children())
            "media" -> media(attrs)
            "blockCard", "embedCard" -> attrs.text("url").orEmpty()
            else -> {
                unknown += kind.toString()
                val children = node.children()
                if (children.isNotEmpty() && children.all { it.type() in INLINE }) {
                    inlines(node)
                } else {
                    join(children).ifEmpty { node.text("text").orEmpty() }
                }
            }
        }
    }

    private fun list(
        node: JsonNode,
        ordered: Boolean,
    ): String =
        node
            .children()
            .flatMapIndexed { index, item ->
                val marker = if (ordered) "${index + 1}. " else "- "
                val lines = join(item.children(), separator = "\n").split("\n")
                listOf(marker + lines.first()) + lines.drop(1).map { if (it.isEmpty()) "" else " ".repeat(marker.length) + it }
            }.joinToString("\n")

    private fun task(item: JsonNode): String {
        val done = item.attrs().text("state") == "DONE"
        return "- [${if (done) "x" else " "}] " + inlines(item)
    }

    private fun table(node: JsonNode): String {
        val rows =
            node
                .children()
                .map { row -> row.children().map { cell(it) } }
                .filter { it.isNotEmpty() }
        if (rows.isEmpty()) return ""
        val width = rows.maxOf { it.size }
        val padded = rows.map { it + List(width - it.size) { "" } }
        val lines = listOf("| " + padded.first().joinToString(" | ") + " |", "|" + "---|".repeat(width))
        return (lines + padded.drop(1).map { "| " + it.joinToString(" | ") + " |" }).joinToString("\n")
    }

    private fun cell(cell: JsonNode): String =
        join(cell.children(), separator = "\n")
            .split("\n")
            .joinToString(" ")
            .replace("|", "\\|")
            .trim()

    // ── inline ──────────────────────────────────────────────────────────────

    private fun inlines(node: JsonNode): String = node.children().joinToString("") { inline(it) }.trim()

    private fun inline(node: JsonNode): String {
        val attrs = node.attrs()
        return when (val kind = node.type()) {
            "text" -> text(node)
            "hardBreak" -> "  \n"
            "mention" -> "@" + attrs.text("text").orEmpty().trimStart('@')
            "emoji" -> attrs.text("text") ?: attrs.text("shortName").orEmpty()
            "status" -> "[${attrs.raw("text")}]"
            "date" -> date(attrs.raw("timestamp"))
            "inlineCard" -> attrs.raw("url")
            "mediaInline" -> media(attrs)
            "placeholder" -> attrs.raw("text")
            else -> {
                unknown += kind.toString()
                node.children().joinToString("") { inline(it) }.ifEmpty { node.text("text").orEmpty() }
            }
        }
    }

    private fun text(node: JsonNode): String {
        val raw = node.text("text").orEmpty()
        val core = raw.trim { it.isWhitespace() }
        if (core.isEmpty()) return raw
        val lead = raw.takeWhile { it.isWhitespace() }
        val trail = raw.takeLastWhile { it.isWhitespace() }
        var text = core
        var href: String? = null
        // Jira often keeps the space inside the formatting ("As a " in bold); markdown's "**As a **" does not close, so the
        // spaces go outside the markers.
        for (mark in node.path("marks")) {
            when (mark.type()) {
                "code" -> text = "`$text`"
                "strong" -> text = "**$text**"
                "em" -> text = "*$text*"
                "strike" -> text = "~~$text~~"
                "link" -> href = mark.attrs().text("href")
            }
        }
        href?.let { text = if (it == core) it else "[$text]($it)" }
        return lead + text + trail
    }

    private fun media(attrs: JsonNode): String {
        val found = mediaLink(attrs)
        val name = found?.first ?: attrs.text("alt") ?: attrs.text("id") ?: "?"
        val link = found?.second ?: return "[attachment: $name]"
        // <…> keeps a file name with spaces a working link.
        return if (IMAGE_SUFFIXES.any { name.lowercase().endsWith(it) }) "![$name](<$link>)" else "[$name](<$link>)"
    }

    private fun quote(text: String): String = text.split("\n").joinToString("\n") { if (it.isEmpty()) ">" else "> $it" }

    private fun date(timestamp: String): String = timestamp.toLongOrNull()?.let { DAY.format(Instant.ofEpochMilli(it)) } ?: timestamp

    private companion object {
        const val MAX_HEADING = 6
        val INLINE = setOf("text", "hardBreak", "mention", "emoji", "status", "date", "inlineCard", "mediaInline", "placeholder")
        val IMAGE_SUFFIXES = listOf(".png", ".jpg", ".jpeg", ".gif", ".webp", ".bmp", ".svg")
        val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC)
        val EMPTY: JsonNode = JsonNodeFactory.instance.objectNode()

        fun JsonNode.type(): String? = get("type")?.takeIf { it.isTextual }?.asText()

        fun JsonNode.children(): List<JsonNode> = get("content")?.takeIf { it.isArray }?.toList().orEmpty()

        fun JsonNode.attrs(): JsonNode = get("attrs")?.takeIf { it.isObject } ?: EMPTY

        /** A non-empty text attribute — the `attrs.get(x) or default` of the Python original. */
        fun JsonNode.text(name: String): String? = get(name)?.takeUnless { it.isNull || it.isContainerNode }?.asText()?.takeIf { it.isNotEmpty() }

        /** An attribute as text, empty when absent — the `attrs.get(x, "")` of the Python original. */
        fun JsonNode.raw(name: String): String = get(name)?.takeUnless { it.isNull || it.isContainerNode }?.asText().orEmpty()

        fun JsonNode.int(name: String): Int? = get(name)?.asInt()?.takeIf { it != 0 }
    }
}
