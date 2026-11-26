package com.synder.cruise.sources

/**
 * Which links in a ticket are sources of [kind]: a regular expression found in a link, whose first group is the id — the
 * issue key, the Figma file. A `jira` link counts only on the portal's own Jira, the one it can read.
 */
data class LinkRule(
    val kind: String,
    val match: String,
) {
    /** Compiled once: a rule is read for every link of every ticket. */
    val regex: Regex by lazy { Regex(match) }

    internal fun toJson(): Map<String, Any> = linkedMapOf("kind" to kind, "match" to match)

    companion object {
        const val JIRA = "jira"
        const val FIGMA = "figma"

        /** The kinds the collector's own rules find. Confluence and the rest come with their connectors. */
        val KINDS: Set<String> = linkedSetOf(JIRA, FIGMA)

        /** A page of the Confluence site: found by the connector's site, not by a rule. */
        const val CONFLUENCE = "confluence"

        /** The kinds the portal itself names: a recipe or a log source may not take one. */
        val BUILT_IN: Set<String> = linkedSetOf(JIRA, FIGMA, CONFLUENCE)
    }
}
