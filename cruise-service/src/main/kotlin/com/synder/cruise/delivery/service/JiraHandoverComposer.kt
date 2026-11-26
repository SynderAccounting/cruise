package com.synder.cruise.delivery.service

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.dto.JiraHandoverAnswer
import com.synder.cruise.delivery.dto.JiraHandoverMigration

/**
 * The Jira fields of a QA hand-over, composed from its answer: Notes for QA and Migration config. Both are composed
 * whatever Settings writes; the service leaves out a field that is off.
 *
 * The answer is lists; the shape is the portal's. Notes for QA always has exactly two sections, in this order, and a
 * section with nothing in it says [NOTHING_TO_ADD]; Migration config says [NO_MIGRATIONS] when the release needs nothing.
 * So neither a session ignoring its prompt nor an agent on an old brief can add a section, drop one, or leave a field
 * empty.
 *
 * What it guarantees about the items is narrower: it can only delete or shorten, never improve. A QA item carrying code,
 * a link, a file name or path, or a dev-tools step is dropped whole — QA reads a ticket field, not a diff — and the
 * reason is kept for the log. A migration item is cleaned instead and never dropped for naming a table or a file: losing
 * one would write "None" over a real migration. "None" spelled as an item is no item. Pure string work, no I/O.
 */
object JiraHandoverComposer {
    const val TEST_HEADING = "What to test on top of the ticket:"
    const val AFFECTED_HEADING = "What else could be affected:"
    const val NOTHING_TO_ADD = "Nothing to add."
    const val NO_MIGRATIONS = "None"

    /** Notes for QA of a task that closes without a QA phase: nothing is handed to QA, and the field says so. */
    const val QA_SKIPPED = "QA was skipped."
    const val MAX_TEST_ITEMS = 6
    const val MAX_AFFECTED_ITEMS = 5
    const val MAX_MIGRATION_ITEMS = 5

    /** The prompt asks for 200; past this an item is cut at a word. */
    const val MAX_ITEM_CHARS = 300

    /** Notes for QA with nothing in either section — what Fill in by hand starts from, and what a blank one writes. */
    const val EMPTY_NOTES = "$TEST_HEADING\n$NOTHING_TO_ADD\n\n$AFFECTED_HEADING\n$NOTHING_TO_ADD"

    /** The two field texts, and every item that did not make it with why. */
    data class Composed(
        val qaNotes: String,
        val migration: String,
        val dropped: List<String>,
    )

    fun compose(
        answer: JiraHandoverAnswer,
        multiRepo: Boolean,
    ): Composed {
        val dropped = mutableListOf<String>()
        val test = qaItems(answer.whatToTestOnTopOfTheTicket, MAX_TEST_ITEMS, dropped)
        val affected = qaItems(answer.whatElseCouldBeAffected, MAX_AFFECTED_ITEMS, dropped)
        val migration = migrationItems(answer.migrationConfig, multiRepo, dropped)
        val qaNotes = section(TEST_HEADING, test) + "\n\n" + section(AFFECTED_HEADING, affected)
        return Composed(qaNotes, migration.joinToString("\n") { "- $it" }.ifEmpty { NO_MIGRATIONS }, dropped)
    }

    /**
     * A session's last message, read as the answer: the JSON object in it — inside a code fence or among prose, since a
     * model asked for nothing but JSON does not always manage — with the three lists read leniently: a migration may come
     * as a plain string. Refused when there is no object, or none of the three lists: an answer to another question.
     */
    fun parseAnswer(
        text: String,
        mapper: ObjectMapper,
    ): JiraHandoverAnswer {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        require(start >= 0 && end > start) { "the answer is no JSON object: ${quote(text)}" }
        val node =
            try {
                mapper.readTree(text.substring(start, end + 1))
            } catch (e: Exception) {
                throw IllegalArgumentException("the answer is no JSON object: ${quote(text)}", e)
            }
        require(KEYS.any { node.has(it) }) { "the answer has none of ${KEYS.joinToString(", ")}: ${quote(text)}" }
        return JiraHandoverAnswer(
            whatToTestOnTopOfTheTicket = strings(node["whatToTestOnTopOfTheTicket"]),
            whatElseCouldBeAffected = strings(node["whatElseCouldBeAffected"]),
            migrationConfig =
                node["migrationConfig"]?.takeIf { it.isArray }?.map { item ->
                    if (item.isObject) {
                        JiraHandoverMigration(item["repo"]?.takeUnless { it.isNull }?.asText(), item["change"]?.asText().orEmpty())
                    } else {
                        JiraHandoverMigration(null, item.asText())
                    }
                } ?: emptyList(),
        )
    }

    private val KEYS = listOf("whatToTestOnTopOfTheTicket", "whatElseCouldBeAffected", "migrationConfig")

    private fun strings(node: JsonNode?): List<String> = node?.takeIf { it.isArray }?.map { it.asText() } ?: emptyList()

    private fun quote(text: String): String = "\"" + text.trim().take(200) + (if (text.trim().length > 200) "…" else "") + "\""

    private fun section(
        heading: String,
        items: List<String>,
    ): String = heading + "\n" + (items.joinToString("\n") { "- $it" }.ifEmpty { NOTHING_TO_ADD })

    private fun qaItems(
        raw: List<String>,
        max: Int,
        dropped: MutableList<String>,
    ): List<String> {
        val kept = LinkedHashMap<String, String>() // lower-cased text -> text as written; the first spelling wins
        for (item in raw) {
            val text = oneLine(item)
            if (text.isEmpty() || saysNothing(text)) continue
            val why = whyNotForQa(text)
            if (why != null) {
                dropped += "${quote(text)} — $why"
                continue
            }
            kept.putIfAbsent(text.lowercase(), shortened(text))
        }
        return capped(kept.values.toList(), max, dropped)
    }

    private fun migrationItems(
        raw: List<JiraHandoverMigration>,
        multiRepo: Boolean,
        dropped: MutableList<String>,
    ): List<String> {
        val kept = LinkedHashMap<String, String>()
        for (item in raw) {
            val change = cleanMigration(item.change)
            if (change.isEmpty() || saysNothing(change)) continue
            val repo = item.repo?.trim()?.takeIf { multiRepo && it.isNotEmpty() }
            val line = shortened(if (repo != null) "$repo: $change" else change)
            kept.putIfAbsent(line.lowercase(), line)
        }
        return capped(kept.values.toList(), MAX_MIGRATION_ITEMS, dropped)
    }

    private fun capped(
        items: List<String>,
        max: Int,
        dropped: MutableList<String>,
    ): List<String> {
        items.drop(max).forEach { dropped += "${quote(it)} — over the limit of $max" }
        return items.take(max)
    }

    /** Why [text] must not reach QA, or null — the rules the Notes for QA of implement.md were held to, applied to one item. */
    private fun whyNotForQa(text: String): String? {
        val lower = text.lowercase()
        return when {
            text.contains('`') || FENCE.containsMatchIn(text) -> "code"
            lower.contains("http://") || lower.contains("https://") -> "a link"
            FILE_PATH.containsMatchIn(text) -> "a file name or path"
            DEV_TOOLS.any { lower.contains(it) } -> "a dev-tools or terminal step"
            HAND_PASTE.any { lower.contains(it) } -> "a hand-pasted link"
            else -> null
        }
    }

    private fun cleanMigration(text: String): String =
        oneLine(
            oneLine(text)
                .replace("`", "")
                .replace(URL, "")
                .replace(EMPTY_BRACKETS, ""),
        ).trimEnd(',', ';', ' ')

    /** One line: inner whitespace collapsed, the item's own bullet or number dropped. */
    private fun oneLine(text: String): String = BULLET.replace(WHITESPACE.replace(text, " ").trim(), "").trim()

    private fun shortened(text: String): String {
        if (text.length <= MAX_ITEM_CHARS) return text
        val cut = text.take(MAX_ITEM_CHARS)
        val atWord = cut.substringBeforeLast(' ').takeIf { it.length > MAX_ITEM_CHARS / 2 } ?: cut
        return atWord.trimEnd(',', ';', ' ') + "…"
    }

    private fun saysNothing(text: String): Boolean {
        val bare = text.lowercase().trimEnd('.', '!', ' ')
        return bare in NOTHING || NO_CHANGES.matches(bare)
    }

    private val NOTHING =
        setOf(
            "none",
            "n/a",
            "na",
            "no",
            "nothing",
            "-",
            "—",
            "nothing to add",
            "nothing else to add",
            "not applicable",
            "nothing changed",
            "no changes",
            "no change",
        )

    /** "No DB changes", "no config or database migrations" — a sentence saying there is nothing. */
    private val NO_CHANGES = Regex("""^no ([\w/-]+ )*(changes?|migrations?)$""")

    private val FENCE = Regex("""(```|~~~)""")

    // No bare "js": Node.js and React.js are product names in ordinary QA prose.
    private val FILE_PATH =
        Regex(
            """\bsrc/|\b[\w.\-/]+\.(kt|kts|java|groovy|gradle|ts|tsx|jsx|sql|xml|ya?ml|json|md|properties)\b""",
            RegexOption.IGNORE_CASE,
        )

    private val DEV_TOOLS =
        listOf("dev tools", "devtools", "developer tools", "browser console", "network tab", "inspect element", "curl ", "localhost:", "127.0.0.1")

    private val HAND_PASTE = listOf("copy the link", "copy/paste", "copy-paste", "paste the link", "paste the url")

    private val BULLET = Regex("""^([-*•]|\d+[.)])\s+""")
    private val WHITESPACE = Regex("""\s+""")
    private val URL = Regex("""https?://[^\s)]+""", RegexOption.IGNORE_CASE)
    private val EMPTY_BRACKETS = Regex("""\(\s*(see|at|in|from)?\s*\)""", RegexOption.IGNORE_CASE)
}
