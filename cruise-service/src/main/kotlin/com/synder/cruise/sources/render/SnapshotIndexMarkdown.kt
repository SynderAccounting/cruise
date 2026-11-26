package com.synder.cruise.sources.render

import com.synder.cruise.sources.collector.domain.SourceItem
import com.synder.cruise.sources.collector.domain.SourceItemKind
import com.synder.cruise.sources.collector.domain.SourceItemStatus
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * `sources/index.md` — what a snapshot holds and what it could not load, for a person or a phase reading the folder: a port
 * of the analyst agent's `_write_index`. Two tables: **Loaded** — the source, its file, who loaded it and when, why — and
 * **Needed, not loaded** — the kind, the link, who asked and when, why it mattered and what went wrong. The database
 * holds the same items; this is their page.
 */
object SnapshotIndexMarkdown {
    fun render(
        issueKey: String,
        number: Int,
        items: List<SourceItem>,
    ): String {
        val ordered = items.sortedWith(compareBy<SourceItem> { ORDER.indexOf(it.kind) }.thenBy { it.createdAt ?: Instant.EPOCH })
        val loaded = ordered.filter { it.status == SourceItemStatus.LOADED }
        val needed = ordered.filter { it.status == SourceItemStatus.NOT_LOADED }
        val lines =
            mutableListOf(
                "# Sources — $issueKey, snapshot $number",
                "",
                "The ticket itself is [../ticket.md](<../ticket.md>). Below: everything the collector took with it, and what it " +
                    "wanted and could not load.",
                "",
                "## Loaded",
                "",
            )
        if (loaded.isEmpty()) {
            lines += "_Nothing yet._"
        } else {
            lines += listOf("| Source | Saved as | Loaded by | Why |", "|---|---|---|---|")
            lines += loaded.map { "| ${label(it)}: ${cell(it.title ?: it.sourceId)} | ${savedAs(it)} | ${by(it)} | ${cell(it.reason)} |" }
        }
        lines += listOf("", "## Needed, not loaded", "")
        if (needed.isEmpty()) {
            lines += "_Nothing._"
        } else {
            lines += listOf("| Kind | Link | Asked by | Why |", "|---|---|---|---|")
            lines +=
                needed.map {
                    val why = listOfNotNull(it.reason, it.problem).joinToString("; ")
                    "| ${label(it)} | ${cell(it.ref ?: it.title ?: it.sourceId)} | ${by(it)} | ${cell(why)} |"
                }
        }
        return lines.joinToString("\n") + "\n"
    }

    /** Ticket first, then its files, the code, and what the ticket links to — each group in the order it was met. */
    private val ORDER =
        listOf(
            SourceItemKind.CRUISE_TASK,
            SourceItemKind.GITHUB_ISSUE,
            SourceItemKind.JIRA_ISSUE,
            SourceItemKind.JIRA_ATTACHMENT,
            SourceItemKind.REPOSITORY,
            SourceItemKind.JIRA_LINKED_ISSUE,
            SourceItemKind.CONFLUENCE_PAGE,
            SourceItemKind.FIGMA,
            SourceItemKind.DATA_API,
            SourceItemKind.LOGS,
        )

    private val MINUTE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC)

    private fun label(item: SourceItem): String =
        when (item.kind) {
            SourceItemKind.JIRA_ISSUE, SourceItemKind.JIRA_LINKED_ISSUE -> "Jira issue"
            SourceItemKind.CRUISE_TASK -> "Cruise task"
            SourceItemKind.GITHUB_ISSUE -> "GitHub issue"
            SourceItemKind.JIRA_ATTACHMENT -> "Attachment"
            SourceItemKind.FIGMA -> "Figma"
            SourceItemKind.REPOSITORY -> "Repository"
            SourceItemKind.CONFLUENCE_PAGE -> "Confluence page"
            SourceItemKind.DATA_API -> "Data API"
            SourceItemKind.LOGS -> "Logs"
        }

    /** A file under `sources/` is linked from here; one beside it is linked a folder up; a repository names its commit. */
    private fun savedAs(item: SourceItem): String {
        val path = item.path ?: return item.revision?.let { "`$it`" } ?: "—"
        val relative = if (path.startsWith("sources/")) path.removePrefix("sources/") else "../$path"
        return "[${cell(relative)}](<$relative>)"
    }

    private fun by(item: SourceItem): String = item.loadedBy + (item.createdAt?.let { ", ${MINUTE.format(it)}" } ?: "")

    private fun cell(value: String): String = value.replace("|", "\\|").replace("\n", " ")
}
