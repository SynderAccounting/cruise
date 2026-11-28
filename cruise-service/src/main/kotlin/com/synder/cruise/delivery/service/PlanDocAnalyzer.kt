package com.synder.cruise.delivery.service

/**
 * Reads facts out of a phase document that the portal reacts to.
 *
 * The PLAN prompt's OUTPUT template tells the agent to print "# Decomposition (if guardrail
 * triggered)", so the heading on its own proves nothing — only a heading with a real plan under it
 * means the PR-size guardrail actually fired. The task card's guardrail banner is driven from this,
 * which is why a plain substring match lit it up on virtually every task.
 */
object PlanDocAnalyzer {
    private val HEADING = Regex("^(#{1,6})[ \t]*decomposition\\b.*$", RegexOption.IGNORE_CASE)
    private val ANY_HEADING = Regex("^(#{1,6})(\\s.*)?$")
    private val HTML_COMMENT = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
    private val LIST_ITEM = Regex("^([-*+]\\s|\\d+[.)]\\s)")
    private val FENCE = Regex("^\\s*(```|~~~)")

    /** Phrases an agent uses to say the guardrail did NOT fire; matched on word boundaries. */
    private val DISMISSALS =
        listOf(
            "n/a",
            "na",
            "none",
            "no decomposition",
            "not required",
            "not needed",
            "not applicable",
            "not necessary",
            "no need",
            "nothing to decompose",
            "within limits",
            "within the limits",
            "fits in one",
            "single pr",
            "one pr",
        )
    private val DISMISSAL =
        Regex("\\b(${DISMISSALS.joinToString("|")})\\b", RegexOption.IGNORE_CASE)

    /**
     * True when [markdown] has a "Decomposition" section that actually proposes work. Sub-headings
     * stay inside the section; a heading of the same or a higher level ends it. A section that is
     * empty, dismissed in so many words ("N/A", "not required", "within limits"), or a single
     * unstructured sentence does not count — a real decomposition proposes sub-tasks.
     */
    fun hasDecompositionSection(markdown: String): Boolean {
        val lines = markdown.lines()
        val start = lines.indexOfFirst { HEADING.matches(it.trimEnd()) }
        if (start < 0) return false
        val level =
            HEADING
                .matchEntire(lines[start].trimEnd())
                ?.groupValues
                ?.get(1)
                ?.length ?: return false

        var inFence = false
        val body = mutableListOf<String>()
        for (line in lines.drop(start + 1)) {
            if (FENCE.containsMatchIn(line)) inFence = !inFence
            if (!inFence) {
                val heading = ANY_HEADING.matchEntire(line.trimEnd())
                if (heading != null && heading.groupValues[1].length <= level) break
            }
            body += line
        }

        val content =
            HTML_COMMENT
                .replace(body.joinToString("\n"), " ")
                .lines()
                .map { it.trim() }
                .filter { line -> line.any { it.isLetterOrDigit() } }
        if (content.isEmpty()) return false
        if (DISMISSAL.containsMatchIn(content.first())) return false
        val structured = content.any { LIST_ITEM.containsMatchIn(it) || ANY_HEADING.matches(it) }
        return structured || content.size >= 3
    }
}
