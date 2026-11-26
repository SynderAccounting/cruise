package com.synder.cruise.sources.collector

import com.synder.cruise.sources.LinkRule
import com.synder.cruise.sources.canonicalSourceSettings
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** Which links in a ticket.md are sources — by the example organization's rules. */
class TicketLinksTest {
    private val rules = canonicalSourceSettings().collector().links

    private fun find(
        rules: List<LinkRule> = this.rules,
        jiraHost: String? = "x.atlassian.net",
    ) = TicketLinks.find(ticket, "ACME-1") { url, where -> TicketLinks.byRules(url, where, rules, jiraHost, "ACME-1") }

    private val ticket =
        """
        # ACME-1 — Export

        > Collected from Jira.

        ## Meta

        | Jira | [ACME-1](https://x.atlassian.net/browse/ACME-1) |
        | Parent | https://x.atlassian.net/browse/ACME-0 |

        ## What could not be loaded

        - Web links: https://x.atlassian.net/browse/ACME-77 refused

        ## Description

        See https://x.atlassian.net/browse/ACME-2, the design https://www.figma.com/design/AbCdEfGhIj12/App?node-id=1-23&t=x.
        Also https://other.atlassian.net/browse/OT-5 and our own https://x.atlassian.net/browse/ACME-1.

        ## Parent: ACME-0 — Epic

        Mentions https://x.atlassian.net/browse/ACME-9.

        ## Linked issues

        - blocks ACME-2 — API (Done)
        - is blocked by ACME-3 — DB

        ## Subtasks

        - ACME-4 — Tests (To Do)

        ## Comments (2, oldest first — the newest one wins)

        ### 1. Ann, 2026-10-02 10:00

        The whole file: https://www.figma.com/file/ZyXwVuTsRq98/Old;

        ## Attachments

        | [a.png](<attachments/a.png>) | https://x.atlassian.net/browse/ACME-8 |
        """.trimIndent()

    @Test
    fun `the ticket's links are found once each, in its order, with the section they are in`() {
        val links = find()

        assertThat(links).containsExactly(
            TicketLink("jira", "ACME-2", "jira:ACME-2", "Description"),
            TicketLink("figma", "https://www.figma.com/design/AbCdEfGhIj12/App?node-id=1-23&t=x", "figma:AbCdEfGhIj12:1:23", "Description"),
            TicketLink("jira", "ACME-3", "jira:ACME-3", "Linked issues"),
            TicketLink("jira", "ACME-4", "jira:ACME-4", "Subtasks"),
            TicketLink("figma", "https://www.figma.com/file/ZyXwVuTsRq98/Old", "figma:ZyXwVuTsRq98:file", "Comments"),
        )
    }

    @Test
    fun `without the portal's Jira host no Jira link is a source, but the lists still are`() {
        val links = find(jiraHost = null)

        assertThat(links.filter { it.kind == "jira" }.map { it.ref }).containsExactly("ACME-2", "ACME-3", "ACME-4")
        assertThat(links.first { it.ref == "ACME-2" }.where).isEqualTo("Linked issues")
    }

    @Test
    fun `the rules are the settings' - a link no rule matches is no source`() {
        val onlyDesign = listOf(LinkRule("figma", """https?://(?:www\.)?figma\.com/design/([A-Za-z0-9]{10,})"""))

        val links = find(rules = onlyDesign)

        assertThat(links.map { it.sourceId }).containsExactly("figma:AbCdEfGhIj12:1:23", "jira:ACME-2", "jira:ACME-3", "jira:ACME-4")
    }
}
