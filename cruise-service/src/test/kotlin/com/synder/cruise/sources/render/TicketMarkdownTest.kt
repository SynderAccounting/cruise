package com.synder.cruise.sources.render

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import java.time.Instant
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** ticket.md: the Python agent's sections, in its order — the one file every phase will read first. */
class TicketMarkdownTest {
    private val mapper = ObjectMapper()

    private fun json(text: String): JsonNode = mapper.readTree(text)

    private fun paragraph(text: String) = """{"type":"doc","content":[{"type":"paragraph","content":[{"type":"text","text":"$text"}]}]}"""

    private val issue =
        json(
            """
            {"key": "ACME-1",
             "names": {"customfield_10000": "Technical details", "customfield_10001": "Team Effort", "customfield_10002": "Rank",
                       "customfield_10003": "Affected Products", "customfield_10004": "Config", "customfield_10005": "Story points"},
             "fields": {
               "summary": "Export invoices",
               "issuetype": {"name": "Story"}, "status": {"name": "In Progress"}, "priority": {"name": "High"},
               "assignee": {"displayName": "Ann"}, "reporter": {"displayName": "Bob"},
               "labels": ["AI", "backend"], "components": [{"name": "Exports"}], "fixVersions": [{"name": "1.2"}],
               "parent": {"key": "ACME-0", "fields": {"summary": "Invoices epic", "status": {"name": "Open"}}},
               "created": "2026-10-01T09:15:00.000+0000", "updated": "2026-10-14T17:03:10.123+0000", "duedate": "2026-11-01",
               "description": {"type": "doc", "content": [
                 {"type": "paragraph", "content": [{"type": "text", "text": "As a user"}]},
                 {"type": "mediaSingle", "content": [{"type": "media", "attrs": {"alt": "shot.png"}}]},
                 {"type": "layoutSection", "content": [{"type": "paragraph", "content": [{"type": "text", "text": "in a layout"}]}]}]},
               "customfield_10000": ${paragraph("Use the v2 API")},
               "environment": ${paragraph("staging")},
               "customfield_10001": {"value": "M"},
               "customfield_10002": "0|i0001:",
               "customfield_10003": [{"value": "Acme"}, {"value": "Sync"}],
               "customfield_10004": "{\"retries\": 3}",
               "customfield_10005": 5.0,
               "issuelinks": [
                 {"type": {"outward": "blocks", "inward": "is blocked by"}, "outwardIssue": {"key": "ACME-2", "fields": {"summary": "API", "status": {"name": "Done"}}}},
                 {"type": {"inward": "is blocked by"}, "inwardIssue": {"key": "ACME-3", "fields": {"summary": "DB"}}}],
               "subtasks": [{"key": "ACME-4", "fields": {"summary": "Tests", "status": {"name": "To Do"}}}]
             }}
            """,
        )

    private val comments =
        listOf(
            json("""{"author": {"displayName": "Ann"}, "created": "2026-10-02T10:00:00.000+0000", "body": ${paragraph("First")}}"""),
            json("""{"author": {"displayName": "Bob"}, "created": "2026-10-03T11:30:00.000+0000", "body": ${paragraph("Last word")}}"""),
        )

    private val webLinks =
        listOf(
            json("""{"object": {"url": "https://www.figma.com/design/abcdefghij12/App", "title": "Design"}, "application": {"name": "Figma"}}"""),
            json("""{"object": {"url": "https://example.com/spec"}}"""),
        )

    private val parent =
        json(
            """{"key": "ACME-0", "fields": {"summary": "Invoices epic", "issuetype": {"name": "Epic"}, "status": {"name": "Open"},
               "description": ${paragraph("The epic")}}}""",
        )

    private val attachments =
        listOf(
            TicketAttachment(
                meta =
                    json(
                        """{"filename": "shot.png", "mimeType": "image/png", "size": 2048, "author": {"displayName": "Ann"}, "created": "2026-10-02T10:00:00.000+0000"}""",
                    ),
                path = "attachments/shot.png",
                problem = null,
            ),
            TicketAttachment(
                meta = json("""{"filename": "dump.zip", "mimeType": "application/zip", "size": 73400320}"""),
                path = null,
                problem = "skipped: over 50 MB",
            ),
        )

    private val task =
        TicketTask(
            issueKey = "ACME-1",
            summary = "Export invoices",
            owner = "kate@acme.example",
            repos = listOf(TicketRepo(repo = "core", branch = "feature/ACME-1", baseBranch = "production")),
        )

    private val header =
        TicketHeader(
            snapshot = 2,
            collectedAt = Instant.parse("2026-10-15T09:12:44Z"),
            browseUrl = "https://x.atlassian.net/browse",
            taskUrl = "https://cruise.example.com/p/web/delivery/ACME-1",
        )

    private fun ticket(
        notes: List<String> = listOf("Web links: could not be read (HTTP 500)"),
        header: TicketHeader = this.header,
    ) = TicketMarkdown.fromJira(task, issue, comments, webLinks, parent, attachments, notes, header)

    @Test
    fun `the sections come in the agent's order`() {
        val sections = ticket().lines().filter { it.startsWith("## ") }

        assertThat(sections).containsExactly(
            "## Meta",
            "## What could not be loaded",
            "## Description",
            "## Technical details",
            "## environment",
            "## Other fields",
            "## Parent: ACME-0 — Invoices epic",
            "## Linked issues",
            "## Subtasks",
            "## Web links",
            "## Comments (2, oldest first — the newest one wins)",
            "## Attachments",
        )
    }

    @Test
    fun `the title says where the ticket came from and that a snapshot never changes`() {
        val lines = ticket().lines()

        assertThat(lines[0]).isEqualTo("# ACME-1 — Export invoices")
        assertThat(lines[2]).isEqualTo(
            "> Collected from Jira on 2026-10-15 09:12 UTC by the Cruise source collector — snapshot 2. A snapshot never " +
                "changes: Refresh, or a full rework from the first phase, collects the next one.",
        )
    }

    @Test
    fun `meta holds the links, the issue's own fields and the task's repositories`() {
        val ticket = ticket()

        assertThat(ticket).contains(
            """
            | Field | Value |
            |---|---|
            | Jira | [ACME-1](https://x.atlassian.net/browse/ACME-1) |
            | Cruise | [ACME-1](https://cruise.example.com/p/web/delivery/ACME-1) |
            | Type | Story |
            | Status | In Progress |
            | Priority | High |
            | Assignee | Ann |
            | Reporter | Bob |
            | Labels | AI, backend |
            | Components | Exports |
            | Fix versions | 1.2 |
            | Parent | ACME-0 — Invoices epic (Open) |
            | Created | 2026-10-01 09:15 |
            | Updated | 2026-10-14 17:03 |
            | Due | 2026-11-01 |
            | Owner in Cruise | kate@acme.example |
            | Repositories | `core` — branch `feature/ACME-1`, base `production` |
            """.trimIndent(),
        )
    }

    @Test
    fun `a portal without its address configured has no Cruise row`() {
        assertThat(ticket(header = header.copy(taskUrl = null))).doesNotContain("| Cruise |")
    }

    @Test
    fun `what could not be loaded is said before anything else, and only when something was not`() {
        assertThat(ticket()).contains("## What could not be loaded\n\n- Web links: could not be read (HTTP 500)\n")
        assertThat(ticket(notes = emptyList())).doesNotContain("## What could not be loaded")
    }

    @Test
    fun `the description and every rich-text field are sections, images linked to their saved files`() {
        val ticket = ticket()

        assertThat(ticket).contains("## Description\n\nAs a user\n\n![shot.png](<attachments/shot.png>)\n\nin a layout\n")
        assertThat(ticket).contains("## Technical details\n\nUse the v2 API\n")
        assertThat(ticket).contains("## environment\n\nstaging\n")
    }

    @Test
    fun `other fields are the simple ones, sorted, without ranks and without JSON`() {
        assertThat(ticket()).contains(
            """
            ## Other fields

            | Field | Value |
            |---|---|
            | Affected Products | Acme, Sync |
            | Story points | 5 |
            | Team Effort | M |
            """.trimIndent(),
        )
    }

    @Test
    fun `the parent, the links, the subtasks and the web links are listed`() {
        val ticket = ticket()

        assertThat(ticket).contains("## Parent: ACME-0 — Invoices epic\n\nEpic, Open\n\nThe epic\n")
        assertThat(ticket).contains("## Linked issues\n\n- blocks ACME-2 — API (Done)\n- is blocked by ACME-3 — DB\n")
        assertThat(ticket).contains("## Subtasks\n\n- ACME-4 — Tests (To Do)\n")
        assertThat(ticket).contains(
            "## Web links\n\n- [Design](https://www.figma.com/design/abcdefghij12/App) — Figma\n- [https://example.com/spec](https://example.com/spec)\n",
        )
    }

    @Test
    fun `comments come oldest first, the newest marked`() {
        assertThat(ticket()).contains(
            "### 1. Ann, 2026-10-02 10:00\n\nFirst\n\n### 2. Bob, 2026-10-03 11:30 — newest\n\nLast word\n",
        )
    }

    @Test
    fun `attachments link their saved files, or say why they were not saved`() {
        assertThat(ticket()).contains(
            """
            | File | Type | Size | Added |
            |---|---|---|---|
            | [shot.png](<attachments/shot.png>) | image/png | 2 KB | Ann, 2026-10-02 |
            | dump.zip — skipped: over 50 MB | application/zip | 70.0 MB | — |
            """.trimIndent(),
        )
    }

    @Test
    fun `node types the renderer did not know are named at the end`() {
        assertThat(ticket().trimEnd()).endsWith("<!-- ADF node types rendered by recursing into them: layoutSection -->")
    }

    @Test
    fun `a linked issue has the same sections, its attachments listed, not downloaded`() {
        val linked =
            TicketMarkdown.linkedIssue(
                issue =
                    json(
                        """{"key": "ACME-2", "fields": {"summary": "API", "issuetype": {"name": "Task"}, "description": ${paragraph("Do it")},
                    "attachment": [{"filename": "a.log", "mimeType": "text/plain", "size": 10}]}}""",
                    ),
                comments = emptyList(),
                webLinks = emptyList(),
                browseUrl = "https://x.atlassian.net/browse",
                loaded = "Loaded from Jira by the collector on 2026-10-15 09:13 UTC: linked from the ticket (Linked issues)",
            )

        assertThat(linked).startsWith(
            "# ACME-2 — API\n\n> Loaded from Jira by the collector on 2026-10-15 09:13 UTC: linked from the ticket (Linked issues)\n",
        )
        assertThat(linked).contains("| Jira | [ACME-2](https://x.atlassian.net/browse/ACME-2) |")
        assertThat(linked).contains("## Description\n\nDo it\n")
        assertThat(linked).contains("## Comments (0, oldest first — the newest one wins)\n\n_None._\n")
        assertThat(linked).contains("## Attachments (listed, not downloaded)\n\n- a.log (text/plain, 10 B)\n")
    }

    @Test
    fun `a GitHub task's ticket is its issue - name, address, labels, text and people's comments`() {
        val text =
            TicketMarkdown.GitHubIssueText(
                ref = "acme/core#123",
                url = "https://github.com/acme/core/issues/123",
                labels = listOf("cruise", "bug"),
                body = "Totals round half-even.",
                comments = listOf(TicketMarkdown.GitHubIssueText.Comment("ann", "2026-11-05T10:00:00Z", "Still wrong in PDF")),
            )

        val ticket = TicketMarkdown.fromGitHub(task, "Bug", text, emptyList(), header)

        assertThat(ticket).startsWith("# ACME-1 — Export invoices\n")
        assertThat(ticket).contains("Collected from GitHub issue acme/core#123")
        assertThat(ticket).contains("[acme/core#123](https://github.com/acme/core/issues/123)")
        assertThat(ticket).contains("cruise, bug")
        assertThat(ticket).contains("## Description\n\nTotals round half-even.\n")
        assertThat(ticket).contains("## Comments (1, oldest first — the newest one wins)")
        assertThat(ticket).contains("### 1. ann, 2026-11-05T10:00:00Z — newest\n\nStill wrong in PDF\n")
    }
}
