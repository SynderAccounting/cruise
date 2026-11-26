package com.synder.cruise.sources.collector

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.integration.figma.FigmaClient
import com.synder.cruise.integration.figma.FigmaNode
import com.synder.cruise.integration.figma.FigmaNodes
import com.synder.cruise.sources.CollectorFigmaLimits
import com.synder.cruise.sources.canonicalSourceSettings
import com.synder.cruise.sources.collector.domain.SourceItemStatus
import java.nio.file.Path
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.web.client.HttpClientErrorException

/** What a ticket links to, loaded into its snapshot: a linked issue as markdown, a Figma link as its screens. */
class LinkedSourceLoaderTest {
    @TempDir lateinit var base: Path

    private val mapper = ObjectMapper()
    private val items = FakeItems()
    private val recorder by lazy { SnapshotRecorder(UUID.randomUUID(), items.repository) }
    private val folder by lazy { SnapshotFolder(deliverySettings(base)) }
    private val dir by lazy { folder.fresh("ACME-1", 1) }

    private fun json(text: String): JsonNode = mapper.readTree(text)

    private val jira =
        FakeJira(
            issue =
                json(
                    """{"key": "ACME-2", "fields": {"summary": "API", "issuetype": {"name": "Task"}, "attachment": [{"filename": "a.log", "size": 10}]}}""",
                ),
            comments = listOf(json("""{"author": {"displayName": "Ann"}, "created": "2026-10-02T10:00:00.000+0000", "body": "Done?"}""")),
        )

    private fun frame(
        id: String,
        x: Int = 0,
        y: Int = 0,
    ) =
        """{"id": "$id", "name": "Screen $id", "type": "FRAME", "absoluteBoundingBox": {"x": $x, "y": $y, "width": 375, "height": 812}, "children": []}"""

    /** Figma answering from what the test gives it; what it was asked is kept. */
    private inner class FakeFigma(
        val nodes: Map<String, String> = emptyMap(),
        val page: String? = null,
        val renderRefusal: Exception? = null,
    ) {
        val renderCalls = mutableListOf<List<String>>()

        val client: FigmaClient =
            Mockito.mock(FigmaClient::class.java) { call ->
                when (call.method.name) {
                    "nodes" -> {
                        @Suppress("UNCHECKED_CAST")
                        val ids = call.arguments[1] as List<String>
                        FigmaNodes("App", "v42", ids.mapNotNull { id -> nodes[id]?.let { FigmaNode(id, json(it)) } })
                    }
                    "firstPage" -> FigmaNodes("App", "v42", listOfNotNull(page?.let { FigmaNode("0:1", json(it)) }))
                    "renderPngUrls" -> {
                        @Suppress("UNCHECKED_CAST")
                        val ids = call.arguments[1] as List<String>
                        renderCalls += ids
                        renderRefusal?.let { throw it }
                        ids.associateWith { "https://figma-alpha.s3/$it.png" }
                    }
                    "download" -> byteArrayOf(1, 2, 3)
                    else -> null
                }
            }
    }

    private fun loader(figma: FakeFigma = FakeFigma()) = LinkedSourceLoader(jira.client, figma.client, folder, canonicalSourceSettings())

    private fun item(sourceId: String) = items.rows.single { it.sourceId == sourceId }

    @Test
    fun `a linked issue is saved as markdown beside the ticket`() {
        loader().jiraIssue(TicketLink("jira", "ACME-2", "jira:ACME-2", "Linked issues"), "linked from the ticket (Linked issues)", dir, recorder)

        assertThat(dir.resolve("sources/jira/ACME-2.md"))
            .content()
            .startsWith("# ACME-2 — API\n\n> Loaded from Jira by the collector on ")
            .contains(": linked from the ticket (Linked issues)")
            .contains("### 1. Ann, 2026-10-02 10:00 — newest")
            .contains("- a.log (?, 10 B)")
        assertThat(item("jira:ACME-2").path).isEqualTo("sources/jira/ACME-2.md")
        assertThat(item("jira:ACME-2").title).isEqualTo("ACME-2 — API")
        assertThat(recorder.partial).isFalse()
    }

    @Test
    fun `an issue Jira refuses is named with the reason`() {
        jira.failing = setOf("ACME-2")

        loader().jiraIssue(TicketLink("jira", "ACME-2", "jira:ACME-2", "Description"), "linked from the ticket (Description)", dir, recorder)

        assertThat(item("jira:ACME-2").status).isEqualTo(SourceItemStatus.NOT_LOADED)
        assertThat(item("jira:ACME-2").problem).startsWith("Jira refused ACME-2: ACME-2 refused")
    }

    @Test
    fun `a linked frame is one screen, rendered and outlined`() {
        val figma = FakeFigma(nodes = mapOf("1:23" to frame("1:23")))
        val link = TicketLink("figma", "https://www.figma.com/design/AbCdEfGhIj12/App?node-id=1-23", "figma:AbCdEfGhIj12:1:23", "Description")

        loader(
            figma,
        ).figma(
            link,
            "linked from the ticket (Description)",
            dir,
            recorder,
            CollectorFigmaLimits(links = 8, screensPerLink = 12, screensPerRender = 4),
        )

        val file = dir.resolve("sources/figma/AbCdEfGhIj12-1-23.md")
        assertThat(file)
            .content()
            .startsWith("# App — Screen 1:23\n")
            .contains("| Version | v42 |")
            .doesNotContain("| Screens |")
            .contains("## Frame: Screen 1:23 (1:23)")
            .contains("![Screen 1:23](<AbCdEfGhIj12-1-23-files/Screen 1_23-1-23.png>)")
            .contains("FRAME Screen 1:23 — 375x812")
        assertThat(dir.resolve("sources/figma/AbCdEfGhIj12-1-23-files/Screen 1_23-1-23.png")).hasSize(3)
        assertThat(item("figma:AbCdEfGhIj12:1:23").revision).isEqualTo("v42")
    }

    @Test
    fun `a whole file is its first page's screens, up to the limit, rendered a few at a time`() {
        val page =
            """{"id": "0:1", "name": "Page 1", "type": "CANVAS", "children": [${frame("1:3", x = 800)}, ${frame("1:1")}, ${frame("1:2", x = 400)}]}"""
        val figma = FakeFigma(nodes = mapOf("1:1" to frame("1:1"), "1:2" to frame("1:2", x = 400)), page = page)
        val link = TicketLink("figma", "https://www.figma.com/file/AbCdEfGhIj12/App", "figma:AbCdEfGhIj12:file", "Comments")

        loader(
            figma,
        ).figma(link, "linked from the ticket (Comments)", dir, recorder, CollectorFigmaLimits(links = 8, screensPerLink = 2, screensPerRender = 1))

        assertThat(figma.renderCalls).containsExactly(listOf("1:1"), listOf("1:2"))
        assertThat(dir.resolve("sources/figma/AbCdEfGhIj12-file.md"))
            .content()
            .contains("| Screens | 2, each rendered and outlined on its own, top to bottom and left to right as they sit on the first page |")
            .contains("- 1 more screen(s) on the first page not loaded — link one by its node-id to read it")
        assertThat(item("figma:AbCdEfGhIj12:file").title).isEqualTo("App — the first page, 2 screen(s)")
    }

    @Test
    fun `a rate limit stops the renders, and the outlines are still there`() {
        val page = """{"id": "0:1", "name": "Page 1", "type": "CANVAS", "children": [${frame("1:1")}, ${frame("1:2", x = 400)}]}"""
        val tooMany = HttpClientErrorException.create(HttpStatus.TOO_MANY_REQUESTS, "Too Many Requests", HttpHeaders(), ByteArray(0), null)
        val figma = FakeFigma(nodes = mapOf("1:1" to frame("1:1"), "1:2" to frame("1:2", x = 400)), page = page, renderRefusal = tooMany)
        val link = TicketLink("figma", "https://www.figma.com/file/AbCdEfGhIj12/App", "figma:AbCdEfGhIj12:file", "Comments")

        loader(
            figma,
        ).figma(link, "linked from the ticket (Comments)", dir, recorder, CollectorFigmaLimits(links = 8, screensPerLink = 12, screensPerRender = 1))

        assertThat(figma.renderCalls).hasSize(1)
        assertThat(dir.resolve("sources/figma/AbCdEfGhIj12-file.md"))
            .content()
            .contains("- 2 of 2 screen(s) not rendered (")
            .contains("FRAME Screen 1:2")
        assertThat(item("figma:AbCdEfGhIj12:file").status).isEqualTo(SourceItemStatus.LOADED)
    }

    @Test
    fun `a link to nothing Figma can show is named, not loaded`() {
        val link = TicketLink("figma", "https://www.figma.com/design/AbCdEfGhIj12/App?node-id=9-9", "figma:AbCdEfGhIj12:9:9", "Description")

        loader().figma(
            link,
            "linked from the ticket (Description)",
            dir,
            recorder,
            CollectorFigmaLimits(links = 8, screensPerLink = 12, screensPerRender = 4),
        )

        assertThat(item("figma:AbCdEfGhIj12:9:9").problem).startsWith("nothing at that link in Figma")
    }
}
