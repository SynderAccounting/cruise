package com.synder.cruise.sources.render

import com.fasterxml.jackson.databind.JsonNode

/**
 * Log lines as markdown — the analyst agent's `logs_page`: a field table of what was queried, then the lines oldest
 * first, each with the JSON objects it carries — an API request or response, a transaction — unpacked under it, one field
 * a line, empty fields left out. Text runs to [WRAP] characters a line and continues indented, so a reader sees all of
 * it; the file stops at its limit and says how many lines it left out.
 */
object LogMarkdown {
    const val WRAP = 1000

    /** A JSON object a log line carries — `body:{`, `payload: {`, `JSON: {`, `text: '{` — a `{` after a word and a colon. */
    private val JSON_IN_LOG = Regex("""(?:^|[A-Za-z]\s*[:=]\s*'?)(\{)""")

    fun render(
        title: String,
        loaded: String,
        rows: List<Pair<String, String>>,
        lines: List<Pair<String, String>>,
        fileChars: Int,
        json: JsonMarkdown,
    ): String {
        val page =
            mutableListOf(
                "# $title",
                "",
                "> $loaded",
                "",
                "| Field | Value |",
                "|---|---|",
            )
        page += rows.map { (name, value) -> "| $name | ${value.replace("|", "\\|").replace("\n", " ")} |" }
        page +=
            listOf(
                "",
                "Every line passed the connector's masks before it was kept. The JSON a line carries is unpacked under it, one " +
                    "field a line, empty fields left out; text runs to $WRAP characters a line and continues indented.",
                "",
                "## Lines, oldest first",
                "",
            )
        if (lines.isEmpty()) {
            page += "_None: nothing in the window matched the query._"
        } else {
            page += "````text"
            var size = 0
            for ((shown, line) in lines.withIndex()) {
                val entry = entry(line.first, line.second, json)
                size += entry.sumOf { it.length + 1 }
                if (size > fileChars) {
                    page += "… ${lines.size - shown} more line(s) not kept: the file reached $fileChars characters"
                    break
                }
                page += entry
            }
            page += "````"
        }
        return page.joinToString("\n") + "\n"
    }

    /**
     * One log line: its time, its text wrapped, and each JSON object it carries as YAML-like lines under it. A line that
     * is all JSON — one object a line, as many services log — has its time on a line of its own above the object.
     */
    fun entry(
        moment: String,
        message: String,
        json: JsonMarkdown,
    ): List<String> {
        val lines = mutableListOf<String>()
        for (piece in pieces(message)) {
            if (piece is JsonNode) {
                if (lines.isEmpty()) lines += moment
                lines += json.yamlLines(piece, indent = 2)
                continue
            }
            val text = (piece as String).trim()
            for (start in text.indices step WRAP) {
                val chunk = text.substring(start, minOf(text.length, start + WRAP))
                lines += if (lines.isEmpty()) "$moment  $chunk" else "    $chunk"
            }
        }
        return lines.ifEmpty { listOf(moment) }
    }

    /** The message as its text and the JSON objects in it, in order; an object that does not parse stays text. */
    internal fun pieces(message: String): List<Any> {
        val pieces = mutableListOf<Any>()
        var last = 0
        for (match in JSON_IN_LOG.findAll(message)) {
            val index = match.groups[1]!!.range.first
            if (index < last) continue
            val (value, end) = decoded(message, index) ?: continue
            if (value.isObject && !value.isEmpty) {
                // add, not +=: a JsonNode is an Iterable, and += would add its children
                pieces.add(message.substring(last, index))
                pieces.add(value)
                last = end
            }
        }
        pieces.add(message.substring(last))
        return pieces.filter { it !is String || it.isNotBlank() }
    }

    /** The JSON value that starts at [index] of [text], and where it ends — or null when none does. */
    private fun decoded(
        text: String,
        index: Int,
    ): Pair<JsonNode, Int>? =
        runCatching {
            JsonMarkdown.MAPPER.createParser(text.substring(index)).use { parser ->
                val node = parser.readValueAsTree<JsonNode>() ?: return null
                node to index + parser.currentLocation().charOffset.toInt()
            }
        }.getOrNull()
}
