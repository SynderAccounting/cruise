package com.synder.cruise.delivery.needshuman.service

import com.synder.cruise.delivery.needshuman.domain.NeedsHumanReason

/**
 * The lines an agent stops its task with, each at the start of a line of what it wrote: `NEEDS HUMAN: <why>` when it cannot
 * go on without a person, `PLAN CONFLICT: <what>` when its change departs from plan.md. A list mark, a quote or emphasis
 * before the words is allowed; the words are upper case, as the prompts and briefs ask, so prose that merely mentions a
 * person is not one. An empty line, a placeholder such as `<why>` or a "none" says nothing and is skipped.
 */
object StopLines {
    enum class Kind(
        val marker: String,
        val reason: NeedsHumanReason,
    ) {
        NEEDS_HUMAN("NEEDS HUMAN:", NeedsHumanReason.AGENT_ASKED),
        PLAN_CONFLICT("PLAN CONFLICT:", NeedsHumanReason.PLAN_CONFLICT),
    }

    data class Line(
        val kind: Kind,
        val text: String,
    )

    /** Every stop line of [text], in order, each once. */
    fun parse(text: String): List<Line> =
        text
            .lineSequence()
            .mapNotNull { raw ->
                val line = raw.replaceFirst(LEAD, "")
                Kind.entries.firstNotNullOfOrNull { kind ->
                    if (!line.startsWith(kind.marker)) return@firstNotNullOfOrNull null
                    val said =
                        line
                            .substring(kind.marker.length)
                            .trim()
                            .trim('*', '_', '`')
                            .trim()
                    if (said.isEmpty() || PLACEHOLDER.matches(said) || said.lowercase() in NOTHING) null else Line(kind, said)
                }
            }.distinct()
            .toList()

    /** What comes before the words on a line that has them: indentation, list marks, a quote, emphasis, a heading's hashes. */
    private val LEAD = Regex("""^[\s>*_`#+-]*""")
    private val PLACEHOLDER = Regex("""<[^>]*>[.]?""")
    private val NOTHING = setOf("none", "none.", "no", "n/a", "-", "nothing", "nothing.")
}
