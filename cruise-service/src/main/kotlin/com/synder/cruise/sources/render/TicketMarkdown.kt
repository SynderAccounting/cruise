package com.synder.cruise.sources.render

import com.fasterxml.jackson.databind.JsonNode
import java.math.BigDecimal
import java.math.MathContext
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * ticket.md — the one file every phase reads about the task: a port of the analyst agent's `ticket_md.py`
 * (`from_jira`, `linked_issue`), same sections in the same order, so the two snapshots of one ticket compare line by line.
 *
 * It opens with the meta and with what could not be loaded: a reader has to be able to tell "the ticket has no comments"
 * from "the comments could not be read". The Python version's Figma section is gone — the collector writes a design the
 * ticket links to under `sources/figma/`, like any other source.
 */
object TicketMarkdown {
    fun fromJira(
        task: TicketTask,
        issue: JsonNode,
        comments: List<JsonNode>,
        webLinks: List<JsonNode>,
        parent: JsonNode?,
        attachments: List<TicketAttachment>,
        notes: List<String>,
        header: TicketHeader,
    ): String {
        val fields = issue.path("fields")
        val key = issue.text("key") ?: task.issueKey
        val saved = attachments.filter { it.path != null }.associate { it.meta.text("filename") to it.path!! }
        val adf = AdfMarkdown(headingOffset = 2, mediaLink = { attrs -> attrs.text("alt")?.let { name -> saved[name]?.let { name to it } } })

        val out = mutableListOf<String>()
        out += title(key, fields.text("summary") ?: task.summary.orEmpty(), header)
        out += meta(linksTo(key, header) + issueMeta(fields) + cruiseRows(task))
        out += notLoaded(notes)
        out += issueFields(fields, issue.path("names"), adf)
        if (parent != null) out += parentSection(parent)
        out += issueLinks(fields)
        out += webLinkSection(webLinks)
        out += commentSection(comments, adf)
        out += attachmentSection(attachments)
        if (adf.unknown.isNotEmpty()) out += listOf("<!-- ADF node types rendered by recursing into them: ${adf.unknown.joinToString(", ")} -->", "")
        return out.joinToString("\n")
    }

    /**
     * ticket.md of a task made in Cruise: its title, meta and text — there is no Jira issue, so no fields,
     * comments, links or attachments, and the opening says so, as it says where a Jira ticket was collected from.
     */
    fun fromCruise(
        task: TicketTask,
        issueType: String?,
        description: String?,
        notes: List<String>,
        header: TicketHeader,
    ): String {
        val out = mutableListOf<String>()
        out +=
            listOf(
                "# ${task.issueKey} — ${task.summary.orEmpty()}",
                "",
                "> Collected from Cruise on ${MINUTE.format(header.collectedAt)} UTC by the Cruise source collector — snapshot " +
                    "${header.snapshot}. This task was made in Cruise and has no Jira issue: its title and the text below are " +
                    "everything there is — no comments, attachments or links besides what the text names.",
                "",
            )
        out += meta(listOf("Cruise" to header.taskUrl?.let { "[${task.issueKey}]($it)" }, "Type" to issueType) + cruiseRows(task))
        out += notLoaded(notes)
        out += listOf("## Description", "", description?.trim()?.takeIf { it.isNotEmpty() } ?: "_Empty: the task has only its title._", "")
        return out.joinToString("\n")
    }

    /**
     * ticket.md of a GitHub task: its issue's title, meta (the issue, the task, its type and labels), text and the
     * comments people wrote under it, oldest first — the portal's own left out by the caller. No fields or attachments: a
     * GitHub issue has none, and the opening says so.
     */
    fun fromGitHub(
        task: TicketTask,
        issueType: String?,
        issue: GitHubIssueText,
        notes: List<String>,
        header: TicketHeader,
    ): String {
        val out = mutableListOf<String>()
        out +=
            listOf(
                "# ${task.issueKey} — ${task.summary.orEmpty()}",
                "",
                "> Collected from GitHub issue ${issue.ref} on ${MINUTE.format(header.collectedAt)} UTC by the Cruise source " +
                    "collector — snapshot ${header.snapshot}. This task is that issue and has no Jira issue: the issue's text and " +
                    "comments below are everything there is besides what they link to.",
                "",
            )
        out +=
            meta(
                listOf(
                    "GitHub" to issue.url?.let { "[${issue.ref}]($it)" },
                    "Cruise" to header.taskUrl?.let { "[${task.issueKey}]($it)" },
                    "Type" to issueType,
                    "Labels" to issue.labels.joinToString(", ").ifEmpty { null },
                ) + cruiseRows(task),
            )
        out += notLoaded(notes)
        out += listOf("## Description", "", issue.body?.trim()?.takeIf { it.isNotEmpty() } ?: "_Empty: the issue has only its title._", "")
        out += listOf("## Comments (${issue.comments.size}, oldest first — the newest one wins)", "")
        if (issue.comments.isEmpty()) {
            out += listOf("_None._", "")
        } else {
            issue.comments.forEachIndexed { index, comment ->
                val newest = if (index == issue.comments.lastIndex) " — newest" else ""
                out += listOf("### ${index + 1}. ${comment.author}, ${comment.created}$newest", "", comment.text.ifBlank { "_Empty._" }, "")
            }
        }
        return out.joinToString("\n")
    }

    /** What [fromGitHub] writes of an issue: its name and address, labels, text and the comments from people. */
    data class GitHubIssueText(
        val ref: String,
        val url: String?,
        val labels: List<String>,
        val body: String?,
        val comments: List<Comment>,
    ) {
        data class Comment(
            val author: String,
            val created: String,
            val text: String,
        )
    }

    /** Another Jira issue the ticket links to: the same sections as ticket.md, its attachments only listed. */
    fun linkedIssue(
        issue: JsonNode,
        comments: List<JsonNode>,
        webLinks: List<JsonNode>,
        browseUrl: String,
        loaded: String,
    ): String {
        val fields = issue.path("fields")
        val key = issue.text("key").orEmpty()
        val adf = AdfMarkdown(headingOffset = 2)
        val out = mutableListOf("# $key — ${fields.text("summary").orEmpty()}", "", "> $loaded", "")
        out += meta(listOf("Jira" to "[$key](${browseUrl.trimEnd('/')}/$key)") + issueMeta(fields))
        out += issueFields(fields, issue.path("names"), adf)
        out += issueLinks(fields)
        out += webLinkSection(webLinks)
        out += commentSection(comments, adf)
        val listed =
            fields.path("attachment").map { a ->
                "- ${a.text("filename")} (${a.text("mimeType") ?: "?"}, ${size(a.path("size").asLong())})"
            }
        out += listOf("## Attachments (listed, not downloaded)", "") + listed.ifEmpty { listOf("_None._") } + ""
        return out.joinToString("\n")
    }

    // ── sections ──────────────────────────────────────────────────────────────

    private fun title(
        key: String,
        summary: String,
        header: TicketHeader,
    ) = listOf(
        "# $key — $summary",
        "",
        "> Collected from Jira on ${MINUTE.format(header.collectedAt)} UTC by the Cruise source collector — snapshot " +
            "${header.snapshot}. A snapshot never changes: Refresh, or a full rework from the first phase, collects the next one.",
        "",
    )

    private fun linksTo(
        key: String,
        header: TicketHeader,
    ): List<Pair<String, String?>> =
        listOf(
            "Jira" to "[$key](${header.browseUrl.trimEnd('/')}/$key)",
            "Cruise" to header.taskUrl?.let { "[$key]($it)" },
        )

    private fun cruiseRows(task: TicketTask): List<Pair<String, String?>> =
        listOf(
            "Owner in Cruise" to task.owner,
            "Repositories" to
                task.repos.joinToString("<br>") {
                    "`${it.repo}` — branch `${it.branch}`" +
                        it.baseBranch
                            ?.let { base ->
                                ", base `$base`"
                            }.orEmpty()
                },
        )

    private fun meta(rows: List<Pair<String, String?>>): List<String> =
        listOf("## Meta", "", "| Field | Value |", "|---|---|") +
            rows.filter { !it.second.isNullOrEmpty() }.map { (name, value) -> "| $name | ${cell(value!!)} |" } +
            ""

    private fun issueMeta(fields: JsonNode): List<Pair<String, String?>> =
        listOf(
            "Type" to name(fields["issuetype"]),
            "Status" to name(fields["status"]),
            "Priority" to name(fields["priority"]),
            "Assignee" to name(fields["assignee"]),
            "Reporter" to name(fields["reporter"]),
            "Labels" to fields.path("labels").joinToString(", ") { it.asText() },
            "Components" to fields.path("components").joinToString(", ") { name(it) },
            "Fix versions" to fields.path("fixVersions").joinToString(", ") { name(it) },
            "Parent" to issueRef(fields["parent"]),
            "Created" to whenOf(fields["created"]),
            "Updated" to whenOf(fields["updated"]),
            "Due" to fields.text("duedate"),
        )

    /** The description, every rich-text field as a section of its own, the simple fields as a table. */
    private fun issueFields(
        fields: JsonNode,
        names: JsonNode,
        adf: AdfMarkdown,
    ): List<String> {
        val out = mutableListOf("## Description", "", adf.render(fields["description"]).ifEmpty { "_Empty in Jira._" }, "")
        for ((id, value) in fields.properties()) {
            if ((id.startsWith("customfield_") || id == "environment") && isDoc(value)) {
                val text = adf.render(value)
                if (text.isNotEmpty()) out += listOf("## ${names.text(id) ?: id}", "", text, "")
            }
        }
        val other = otherFields(fields, names)
        if (other.isNotEmpty()) {
            out += listOf("## Other fields", "", "| Field | Value |", "|---|---|")
            out += other.map { (name, value) -> "| ${cell(name)} | ${cell(value)} |" } + ""
        }
        return out
    }

    private fun otherFields(
        fields: JsonNode,
        names: JsonNode,
    ): List<Pair<String, String>> =
        fields
            .properties()
            .filter { (id, value) -> id.startsWith("customfield_") && !isDoc(value) }
            .mapNotNull { (id, value) ->
                val text = valueText(value)
                if (text.isEmpty() || text.first() in "{[" || RANK.containsMatchIn(text)) null else (names.text(id) ?: id) to text
            }.sortedBy { it.first.lowercase() }

    private fun parentSection(parent: JsonNode): List<String> {
        val fields = parent.path("fields")
        // A renderer of its own: the parent's images are not among this issue's attachments.
        val text = AdfMarkdown(headingOffset = 3).render(fields["description"])
        return listOf(
            "## Parent: ${parent.text("key")} — ${fields.text("summary")}",
            "",
            "${name(fields["issuetype"])}, ${name(fields["status"])}",
            "",
            text.ifEmpty { "_No description._" },
            "",
        )
    }

    private fun issueLinks(fields: JsonNode): List<String> {
        val out = mutableListOf<String>()
        val links =
            fields.path("issuelinks").mapNotNull { link ->
                val kind = link.path("type")
                when {
                    link.has("outwardIssue") -> "- ${kind.text("outward") ?: "relates to"} ${issueRef(link["outwardIssue"])}"
                    link.has("inwardIssue") -> "- ${kind.text("inward") ?: "relates to"} ${issueRef(link["inwardIssue"])}"
                    else -> null
                }
            }
        if (links.isNotEmpty()) out += listOf("## Linked issues", "") + links + ""
        val subtasks = fields.path("subtasks").map { "- ${issueRef(it)}" }
        if (subtasks.isNotEmpty()) out += listOf("## Subtasks", "") + subtasks + ""
        return out
    }

    private fun webLinkSection(webLinks: List<JsonNode>): List<String> {
        val items =
            webLinks.mapNotNull { link ->
                val target = link.path("object")
                val url = target.text("url") ?: return@mapNotNull null
                val application = link.path("application").text("name")
                "- [${target.text("title") ?: url}]($url)" + (application?.let { " — $it" } ?: "")
            }
        return if (items.isEmpty()) emptyList() else listOf("## Web links", "") + items + ""
    }

    private fun commentSection(
        comments: List<JsonNode>,
        adf: AdfMarkdown,
    ): List<String> {
        val out = mutableListOf("## Comments (${comments.size}, oldest first — the newest one wins)", "")
        if (comments.isEmpty()) return out + listOf("_None._", "")
        comments.forEachIndexed { index, comment ->
            val newest = if (index == comments.lastIndex) " — newest" else ""
            val author = comment.path("author").text("displayName") ?: "?"
            val body = adf.render(comment["body"], headingOffset = 3).ifEmpty { "_Empty._" }
            out += listOf("### ${index + 1}. $author, ${whenOf(comment["created"])}$newest", "", body, "")
        }
        return out
    }

    private fun attachmentSection(entries: List<TicketAttachment>): List<String> {
        val out = mutableListOf("## Attachments", "")
        if (entries.isEmpty()) return out + listOf("_None on the issue._", "")
        out += listOf("| File | Type | Size | Added |", "|---|---|---|---|")
        for (entry in entries) {
            val meta = entry.meta
            val name = cell(meta.text("filename") ?: "?")
            val file = entry.path?.let { "[$name](<$it>)" } ?: "$name — ${entry.problem}"
            val added = listOfNotNull(meta.path("author").text("displayName"), whenOf(meta["created"]).take(10).ifEmpty { null })
            val type = meta.text("mimeType") ?: "—"
            out += "| $file | $type | ${size(meta.path("size").asLong())} | ${added.joinToString(", ").ifEmpty { "—" }} |"
        }
        return out + ""
    }

    private fun notLoaded(notes: List<String>): List<String> =
        if (notes.isEmpty()) emptyList() else listOf("## What could not be loaded", "") + notes.map { "- $it" } + ""

    // ── values ────────────────────────────────────────────────────────────────

    private val RANK = Regex("""^\d\|[0-9a-z]+:""") // Jira's LexoRank values: ordering keys, not information
    private val MINUTE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneOffset.UTC)
    private const val KIB = 1024L
    private const val MIB = 1024L * 1024L
    private const val SIGNIFICANT_DIGITS = 6

    private fun isDoc(value: JsonNode?): Boolean = value != null && value.isObject && value.text("type") == "doc"

    /** A simple field value as text: strings, numbers, options, users, and lists of those. */
    private fun valueText(value: JsonNode?): String =
        when {
            value == null || value.isNull -> ""
            value.isBoolean -> if (value.asBoolean()) "yes" else "no"
            value.isIntegralNumber -> value.asText()
            value.isFloatingPointNumber -> decimal(value.asDouble())
            value.isTextual -> value.asText().trim()
            value.isArray -> value.map { valueText(it) }.filter { it.isNotEmpty() }.joinToString(", ")
            value.isObject -> {
                val main = listOf("value", "displayName", "name", "key").firstNotNullOfOrNull { value.text(it) }.orEmpty()
                val child = value["child"]?.takeIf { it.isObject }?.let { valueText(it) }.orEmpty()
                if (main.isNotEmpty() && child.isNotEmpty()) "$main → $child" else main
            }
            else -> ""
        }

    /** Python's `{:g}`: six significant digits, no trailing zeros, a whole number without its point. */
    private fun decimal(value: Double): String =
        BigDecimal(value).round(MathContext(SIGNIFICANT_DIGITS)).stripTrailingZeros().let {
            if (it.scale() <= 0) it.toBigInteger().toString() else it.toPlainString()
        }

    private fun name(value: JsonNode?): String =
        when {
            value == null || value.isNull -> ""
            value.isObject -> listOf("displayName", "name", "value", "key").firstNotNullOfOrNull { value.text(it) }.orEmpty()
            else -> value.asText()
        }

    private fun issueRef(ref: JsonNode?): String {
        val key = ref?.text("key") ?: return ""
        val fields = ref.path("fields")
        val status = name(fields["status"])
        return "$key — ${fields.text("summary").orEmpty()}" + if (status.isNotEmpty()) " ($status)" else ""
    }

    private fun whenOf(value: JsonNode?): String =
        value
            ?.takeIf { it.isTextual }
            ?.asText()
            ?.take(16)
            ?.replace("T", " ")
            .orEmpty()

    private fun cell(value: String): String = value.replace("|", "\\|").replace("\n", " ")

    private fun size(bytes: Long): String =
        when {
            bytes < KIB -> "$bytes B"
            bytes < MIB -> String.format(Locale.ROOT, "%.0f KB", bytes.toDouble() / KIB)
            else -> String.format(Locale.ROOT, "%.1f MB", bytes.toDouble() / MIB)
        }

    /** A non-empty text value — the `get(x) or default` of the Python original. */
    private fun JsonNode.text(name: String): String? = get(name)?.takeUnless { it.isNull || it.isContainerNode }?.asText()?.takeIf { it.isNotEmpty() }
}
