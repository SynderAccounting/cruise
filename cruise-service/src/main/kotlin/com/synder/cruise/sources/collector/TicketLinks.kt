package com.synder.cruise.sources.collector

import com.synder.cruise.integration.figma.FigmaLinks
import com.synder.cruise.sources.LinkRule
import java.net.URI

/**
 * The sources a ticket.md links to — a port of the analyst agent's `links_in_ticket`, its regular expressions moved to
 * the settings, where they are data: each link found in the ticket is given to a matcher ([SourceKinds.matcher]) that
 * knows every connector's rules. What is known here is only protocol: what a link looks like, and the issue keys in the
 * lists ticket.md itself renders (Linked issues, Subtasks).
 *
 * The ticket's own sections that link to nothing to load are skipped: its Meta (the task's own links), what could not be
 * loaded, its attachments (already in the snapshot) and the parent's text (read as the parent).
 */
object TicketLinks {
    private val URL = Regex("""https?://[^\s<>()\[\]|`"']+""")
    private val LISTED_KEY = Regex("""^- .*?\b([A-Z][A-Z0-9]+-\d+)\b""", RegexOption.MULTILINE)
    private val SKIPPED = setOf("Meta", "What could not be loaded", "Attachments")
    private val LISTS = setOf("Linked issues", "Subtasks")

    /**
     * The sources [markdown] links to, each once, in the order the ticket has them: every link [match] makes a source of
     * — given the link and the section it is in — and the issue keys of ticket.md's own lists.
     */
    fun find(
        markdown: String,
        taskKey: String,
        match: (url: String, where: String) -> TicketLink?,
    ): List<TicketLink> {
        val found = linkedMapOf<String, TicketLink>()

        fun add(link: TicketLink) {
            found.putIfAbsent(link.sourceId, link)
        }
        for ((title, body) in sections(markdown)) {
            if (title in SKIPPED || title.startsWith("Parent:")) continue
            val where = title.substringBefore(" (")
            for (url in URL.findAll(body)) match(url.value.trimEnd('.', ',', ';', ':'), where)?.let(::add)
            if (title in LISTS) {
                LISTED_KEY
                    .findAll(body)
                    .map { it.groupValues[1] }
                    .filter { it != taskKey }
                    .forEach { add(TicketLink(LinkRule.JIRA, it, "jira:$it", where)) }
            }
        }
        return found.values.toList()
    }

    /**
     * The source [url] is by the collector's [rules]: the first rule that matches says its kind and, in its first group,
     * its id. A `jira` link counts only on [jiraHost], and never the task itself.
     */
    fun byRules(
        url: String,
        where: String,
        rules: List<LinkRule>,
        jiraHost: String?,
        taskKey: String,
    ): TicketLink? {
        val (rule, found) = rules.firstNotNullOfOrNull { rule -> rule.regex.find(url)?.let { rule to it } } ?: return null
        val id = found.groupValues.getOrNull(1).orEmpty()
        if (id.isEmpty()) return null
        return when (rule.kind) {
            LinkRule.JIRA -> if (id != taskKey && onJira(url, jiraHost)) TicketLink(rule.kind, id, "jira:$id", where) else null
            LinkRule.FIGMA -> TicketLink(rule.kind, url, "figma:$id:${FigmaLinks.nodeIdOf(url) ?: "file"}", where)
            else -> null
        }
    }

    /** ticket.md's `## ` sections as (title, body); what comes before the first one is a section with no title. */
    internal fun sections(markdown: String): List<Pair<String, String>> {
        val sections = mutableListOf<Pair<String, String>>()
        var title = ""
        val body = mutableListOf<String>()
        for (line in markdown.lines()) {
            if (line.startsWith("## ")) {
                sections += title to body.joinToString("\n")
                title = line.removePrefix("## ").trim()
                body.clear()
            } else {
                body += line
            }
        }
        sections += title to body.joinToString("\n")
        return sections
    }

    /** On the portal's own Jira — the one Jira it can read. */
    private fun onJira(
        url: String,
        jiraHost: String?,
    ): Boolean = jiraHost != null && hostOf(url) == jiraHost.lowercase()

    fun hostOf(url: String): String? = runCatching { URI(url).host?.lowercase() }.getOrNull()
}
