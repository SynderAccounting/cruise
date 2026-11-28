package com.synder.cruise.sources.render

import com.synder.cruise.sources.collector.domain.SourceItem
import com.synder.cruise.sources.collector.domain.SourceItemKind
import com.synder.cruise.sources.collector.domain.SourceItemStatus
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class SnapshotIndexMarkdownTest {
    private val snapshot = UUID.randomUUID()

    private fun item(
        sourceId: String,
        kind: SourceItemKind,
        status: SourceItemStatus = SourceItemStatus.LOADED,
        title: String? = null,
        ref: String? = null,
        path: String? = null,
        revision: String? = null,
        reason: String = "the task",
        problem: String? = null,
        at: String = "2026-10-15T09:12:00Z",
    ) = SourceItem(
        snapshotId = snapshot,
        sourceId = sourceId,
        kind = kind,
        title = title,
        ref = ref,
        path = path,
        revision = revision,
        status = status,
        reason = reason,
        problem = problem,
        loadedBy = "collector",
    ).also { it.createdAt = Instant.parse(at) }

    @Test
    fun `loaded sources link their files, the ticket first, and what is missing says why`() {
        val index =
            SnapshotIndexMarkdown.render(
                "ACME-1",
                2,
                listOf(
                    item(
                        "jira-attachment:7",
                        SourceItemKind.JIRA_ATTACHMENT,
                        title = "a|b.png",
                        path = "attachments/a_b.png",
                        reason = "attached to the issue",
                    ),
                    item("jira:ACME-1", SourceItemKind.JIRA_ISSUE, title = "ACME-1 — Export", path = "ticket.md", at = "2026-10-15T09:13:00Z"),
                    item(
                        "repository:core",
                        SourceItemKind.REPOSITORY,
                        title = "core @ production",
                        revision = "9f2c1e7",
                        reason = "a repository of the task",
                    ),
                    item(
                        "jira-attachment:8",
                        SourceItemKind.JIRA_ATTACHMENT,
                        status = SourceItemStatus.NOT_LOADED,
                        title = "dump.zip",
                        ref = "dump.zip",
                        reason = "attached to the issue",
                        problem = "skipped: over 50 MB",
                    ),
                ),
            )

        assertThat(index).isEqualTo(
            """
            # Sources — ACME-1, snapshot 2

            The ticket itself is [../ticket.md](<../ticket.md>). Below: everything the collector took with it, and what it wanted and could not load.

            ## Loaded

            | Source | Saved as | Loaded by | Why |
            |---|---|---|---|
            | Jira issue: ACME-1 — Export | [../ticket.md](<../ticket.md>) | collector, 2026-10-15 09:13 UTC | the task |
            | Attachment: a\|b.png | [../attachments/a_b.png](<../attachments/a_b.png>) | collector, 2026-10-15 09:12 UTC | attached to the issue |
            | Repository: core @ production | `9f2c1e7` | collector, 2026-10-15 09:12 UTC | a repository of the task |

            ## Needed, not loaded

            | Kind | Link | Asked by | Why |
            |---|---|---|---|
            | Attachment | dump.zip | collector, 2026-10-15 09:12 UTC | attached to the issue; skipped: over 50 MB |

            """.trimIndent(),
        )
    }

    @Test
    fun `an empty snapshot says so in both tables`() {
        val index = SnapshotIndexMarkdown.render("ACME-1", 1, emptyList())

        assertThat(index).contains("## Loaded\n\n_Nothing yet._\n").contains("## Needed, not loaded\n\n_Nothing._\n")
    }
}
