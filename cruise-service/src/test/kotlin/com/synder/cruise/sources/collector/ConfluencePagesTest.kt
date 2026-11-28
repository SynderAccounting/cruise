package com.synder.cruise.sources.collector

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import com.synder.cruise.sources.SourceSettingKeys
import com.synder.cruise.sources.collector.domain.SourceItemKind
import com.synder.cruise.sources.collector.domain.SourceItemStatus
import com.synder.cruise.sources.sourceSettingsOf
import java.nio.file.Path
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** A Confluence page into the snapshot — its body from ADF, its images beside it, the rest listed — as the analyst agent saved one. */
class ConfluencePagesTest {
    @TempDir lateinit var base: Path

    private val mapper = ObjectMapper()
    private val items = FakeItems()
    private val sources = sourceSettingsOf(sectionsWithOn(SourceSettingKeys.CONFLUENCE))
    private val config = sources.confluence()!!

    private val adf =
        """
        {"type":"doc","content":[
          {"type":"heading","attrs":{"level":1},"content":[{"type":"text","text":"Overview"}]},
          {"type":"paragraph","content":[{"type":"text","text":"Payouts are grouped by day."}]},
          {"type":"mediaSingle","content":[{"type":"media","attrs":{"id":"f-1","alt":"flow.png","type":"file"}}]}
        ]}
        """.trimIndent()

    private val confluence =
        FakeConfluence(
            pages =
                mapOf(
                    "42" to
                        mapper.readTree(
                            mapper.writeValueAsString(
                                mapOf(
                                    "id" to "42",
                                    "title" to "Sync settings: payouts",
                                    "version" to mapOf("number" to 3, "createdAt" to "2026-10-01T08:00:00.000Z"),
                                    "body" to mapOf("atlas_doc_format" to mapOf("value" to adf)),
                                    "_links" to mapOf("webui" to "/spaces/ENG/pages/42/Sync+settings"),
                                ),
                            ),
                        ),
                ),
            attachments =
                mapOf(
                    "42" to
                        listOf(
                            attachment("flow.png", "image/png", 9, fileId = "f-1"),
                            attachment("spec.pdf", "application/pdf", 100),
                            attachment("huge.png", "image/png", 20L * 1024 * 1024),
                        ),
                ),
            files = mapOf("/download/attachments/42/flow.png" to "PNG-BYTES".toByteArray()),
        )

    private fun attachment(
        title: String,
        mediaType: String,
        size: Long,
        fileId: String? = null,
    ) = mapper.readTree(
        mapper.writeValueAsString(
            mapOf(
                "id" to "att-$title",
                "title" to title,
                "mediaType" to mediaType,
                "fileSize" to size,
                "fileId" to fileId,
                "downloadLink" to "/download/attachments/42/$title",
            ),
        ),
    )

    private val folder by lazy { SnapshotFolder(deliverySettings(base)) }
    private val dir by lazy { folder.fresh("ACME-1", 1) }
    private val snapshotId = UUID.randomUUID()

    private fun load(id: String = "42") =
        ConfluencePages(confluence.client, folder).load(
            TicketLink("confluence", "https://acme.atlassian.net/wiki/x/Kg", "confluence:$id", "Description"),
            "linked from the ticket (Description)",
            dir,
            SnapshotRecorder(snapshotId, items.repository),
            config,
        )

    @Test
    fun `a page is saved with its content, its images beside it and its other attachments listed`() {
        load()

        val page = base.resolve(".sources/ACME-1/snap-1/sources/confluence/42-sync-settings-payouts.md")
        assertThat(page)
            .content()
            .contains("# Sync settings: payouts")
            .contains("| Confluence | [Sync settings: payouts](https://acme.atlassian.net/wiki/spaces/ENG/pages/42/Sync+settings) |")
            .contains("| Version | 3, 2026-10-01 |")
            .contains("## Overview")
            .contains("Payouts are grouped by day.")
            .contains("![flow.png](<42-sync-settings-payouts-files/flow.png>)")
            .contains("- spec.pdf — listed only: not an image")
            .contains("- huge.png — skipped: over 10 MB")
        assertThat(base.resolve(".sources/ACME-1/snap-1/sources/confluence/42-sync-settings-payouts-files/flow.png")).hasContent("PNG-BYTES")
        val item = items.rows.single()
        assertThat(item.kind).isEqualTo(SourceItemKind.CONFLUENCE_PAGE)
        assertThat(item.status).isEqualTo(SourceItemStatus.LOADED)
        assertThat(item.title).isEqualTo("Sync settings: payouts")
        assertThat(item.ref).isEqualTo("https://acme.atlassian.net/wiki/spaces/ENG/pages/42/Sync+settings")
        assertThat(item.path).isEqualTo("sources/confluence/42-sync-settings-payouts.md")
        assertThat(item.revision).isEqualTo("3")
    }

    @Test
    fun `a page Confluence refuses is recorded with the reason`() {
        load(id = "7")

        val item = items.rows.single()
        assertThat(item.status).isEqualTo(SourceItemStatus.NOT_LOADED)
        assertThat(item.problem).isEqualTo("Confluence refused page 7: [Confluence] HTTP 404: no page 7")
    }

    @Test
    fun `a page keeps no more images than the section allows`() {
        val one = config.copy(images = config.images.copy(maxCount = 0))

        ConfluencePages(confluence.client, folder).load(
            TicketLink("confluence", "42", "confluence:42", "a request"),
            "asked for",
            dir,
            SnapshotRecorder(snapshotId, items.repository),
            one,
        )

        assertThat(base.resolve(".sources/ACME-1/snap-1/sources/confluence/42-sync-settings-payouts.md"))
            .content()
            .contains("- flow.png — not taken: a page keeps its first 0 images")
            .contains("[attachment: flow.png]")
    }

    @Test
    fun `a page past the section's length is cut, saying how long it ran`() {
        val long = """{"type":"doc","content":[{"type":"paragraph","content":[{"type":"text","text":"${"word ".repeat(400)}"}]}]}"""
        confluence.pages +=
            "43" to
            mapper.readTree(
                mapper.writeValueAsString(
                    mapOf("id" to "43", "title" to "Long", "body" to mapOf("atlas_doc_format" to mapOf("value" to long))),
                ),
            )

        ConfluencePages(confluence.client, folder).load(
            TicketLink("confluence", "43", "confluence:43", "a request"),
            "asked for",
            dir,
            SnapshotRecorder(snapshotId, items.repository),
            config.copy(fileChars = 1_000),
        )

        val page = base.resolve(".sources/ACME-1/snap-1/sources/confluence/43-long.md").toFile().readText()
        assertThat(page).contains("_… cut: the page ran to ")
        assertThat(page.length).isLessThan(1_100)
    }

    /** Page 42, sitting under the content [parent] of [type]. */
    private fun underParent(
        parent: String,
        type: String = "page",
    ) {
        val page = confluence.pages.getValue("42").deepCopy<ObjectNode>()
        confluence.pages += "42" to page.put("parentId", parent).put("parentType", type)
    }

    private fun loadExcluding(
        vararg excluded: String,
        id: String = "42",
    ) = ConfluencePages(confluence.client, folder).load(
        TicketLink("confluence", "https://acme.atlassian.net/wiki/x/Kg", "confluence:$id", "Description"),
        "linked from the ticket (Description)",
        dir,
        SnapshotRecorder(snapshotId, items.repository),
        config.copy(exclude = excluded.toList()),
    )

    @Test
    fun `a page under a folder the section keeps out is not taken - nothing of it, not its title`() {
        underParent("7001")
        confluence.parents = mapOf("page:7001" to ("8800100200" to "folder"), "folder:8800100200" to ("1" to "page"))

        loadExcluding("https://acme.atlassian.net/wiki/spaces/Team/folder/8800100200")

        val item = items.rows.single()
        assertThat(item.status).isEqualTo(SourceItemStatus.NOT_LOADED)
        assertThat(item.problem).isEqualTo("not taken: it lies under a part of Confluence that sources.confluence.exclude keeps out")
        assertThat(item.title).isEqualTo("https://acme.atlassian.net/wiki/x/Kg")
        assertThat(base.resolve(".sources/ACME-1/snap-1/sources/confluence")).doesNotExist()
    }

    @Test
    fun `a page the section names itself is kept out too, and one elsewhere is taken`() {
        loadExcluding("42")
        assertThat(items.rows.single().status).isEqualTo(SourceItemStatus.NOT_LOADED)

        items.rows.clear()
        underParent("7001")
        loadExcluding("8800100200")
        assertThat(items.rows.single().status).isEqualTo(SourceItemStatus.LOADED)
    }

    @Test
    fun `a page whose place cannot be told is not taken while anything is kept out`() {
        underParent("7001")
        confluence.lost = setOf("page:7001")

        loadExcluding("8800100200")

        assertThat(items.rows.single().problem).startsWith("not taken: where page 42 lies could not be told")
        assertThat(base.resolve(".sources/ACME-1/snap-1/sources/confluence")).doesNotExist()
    }

    /** Page 42, in the space [spaceId] — whose key the fake answers. */
    private fun inSpace(
        spaceId: String,
        key: String?,
    ) {
        val page = confluence.pages.getValue("42").deepCopy<ObjectNode>()
        confluence.pages += "42" to page.put("spaceId", spaceId)
        if (key != null) confluence.spaces += spaceId to key
    }

    @Test
    fun `a page of a space the section keeps out is not taken, whatever folder it is in`() {
        inSpace("98765", "Team")

        loadExcluding("https://acme.atlassian.net/wiki/spaces/Team")

        assertThat(items.rows.single().problem).isEqualTo("not taken: it lies under a part of Confluence that sources.confluence.exclude keeps out")
        assertThat(base.resolve(".sources/ACME-1/snap-1/sources/confluence")).doesNotExist()
    }

    @Test
    fun `a page of another space is taken, and one whose space cannot be told is not`() {
        inSpace("111", "ENG")
        loadExcluding("https://acme.atlassian.net/wiki/spaces/Team")
        assertThat(items.rows.single().status).isEqualTo(SourceItemStatus.LOADED)

        items.rows.clear()
        inSpace("222", null)
        loadExcluding("https://acme.atlassian.net/wiki/spaces/Team")
        assertThat(items.rows.single().problem).startsWith("not taken: where page 42 lies could not be told")
    }
}
