package com.synder.cruise.sources.collector

import com.fasterxml.jackson.databind.JsonNode
import com.synder.cruise.integration.figma.FigmaClient
import com.synder.cruise.integration.figma.FigmaExtract
import com.synder.cruise.integration.figma.FigmaNode
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.sources.CollectorFigmaLimits
import com.synder.cruise.sources.SourceSettings
import com.synder.cruise.sources.collector.domain.SourceItemKind
import com.synder.cruise.sources.render.TicketMarkdown
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import org.springframework.stereotype.Component
import org.springframework.web.client.HttpClientErrorException

/**
 * Loads what a ticket links to into its snapshot — the analyst agent's loaders for a linked Jira issue and a Figma link,
 * in Cruise. Every Figma read goes through the client's shared gate, so a snapshot keeps the same pace as the phases.
 * What cannot be loaded is recorded on its item with the reason; nothing here fails the collection.
 */
@Component
class LinkedSourceLoader(
    private val jira: JiraClient,
    private val figma: FigmaClient,
    private val folder: SnapshotFolder,
    private val sources: SourceSettings,
) {
    /** Another Jira issue → `sources/jira/<KEY>.md`: the same sections as ticket.md, its attachments listed, not downloaded. */
    fun jiraIssue(
        link: TicketLink,
        reason: String,
        dir: Path,
        recorder: SnapshotRecorder,
    ) {
        val key = link.ref
        val issue =
            try {
                jira.issueDocument(key)
            } catch (e: Exception) {
                recorder.notLoaded(link.sourceId, SourceItemKind.JIRA_LINKED_ISSUE, key, key, reason, "Jira refused $key: ${e.message}")
                return
            }
        val missing = mutableListOf<String>()
        val comments =
            runCatching { jira.allCommentDocuments(key) }.getOrElse {
                missing += "comments beyond the first page could not be read (${it.message})"
                issue
                    .path("fields")
                    .path("comment")
                    .path("comments")
                    .toList()
            }
        val webLinks =
            runCatching { jira.remoteLinkDocuments(key) }.getOrElse {
                missing += "web links could not be read (${it.message})"
                emptyList()
            }
        val loaded =
            "Loaded from Jira by the collector on ${now()}: $reason" + if (missing.isEmpty()) "" else " Not loaded: ${missing.joinToString("; ")}."
        val markdown = TicketMarkdown.linkedIssue(issue, comments, webLinks, jira.browseBaseUrl(), loaded)
        val path = folder.writeText(dir, "sources/jira/$key.md", markdown)
        val summary = issue.path("fields").path("summary").asText()
        recorder.loaded(link.sourceId, SourceItemKind.JIRA_LINKED_ISSUE, "$key — $summary", "${jira.browseBaseUrl()}/$key", path, reason)
    }

    /**
     * A Figma link → `sources/figma/<file>-<node>.md`: the linked frame, or the file's first page; a page or a section split
     * into its screens in reading order, up to the collector's limit; each screen rendered to PNG beside the file — a few
     * per render call — and outlined as text; texts placed beside the screens kept as notes.
     */
    fun figma(
        link: TicketLink,
        reason: String,
        dir: Path,
        recorder: SnapshotRecorder,
        limits: CollectorFigmaLimits,
    ) {
        val (fileKey, nodeId) = figmaIds(link.sourceId)
        val read =
            try {
                if (nodeId != null) figma.nodes(fileKey, listOf(nodeId)) else figma.firstPage(fileKey)
            } catch (e: Exception) {
                recorder.notLoaded(link.sourceId, SourceItemKind.FIGMA, link.ref, link.ref, reason, "Figma refused $fileKey: ${e.message}")
                return
            }
        val linked = read.nodes.map { it.tree }
        val split = FigmaBoards.split(linked)
        if (split.screens.isEmpty()) {
            recorder.notLoaded(
                link.sourceId,
                SourceItemKind.FIGMA,
                link.ref,
                link.ref,
                reason,
                "nothing at that link in Figma — the frame may be gone, or the file not shared with the token's account",
            )
            return
        }
        val what = if (nodeId != null) linked.first().path("name").asText(nodeId) else "the first page"
        val notes = mutableListOf<String>()
        var screens = split.screens.take(limits.screensPerLink)
        if (split.screens.size > screens.size) {
            notes += "${split.screens.size - screens.size} more screen(s) on $what not loaded — link one by its node-id to read it"
        }
        if (nodeId == null) {
            // The page was read shallow: the screens kept are read whole, for their outlines.
            runCatching { figma.nodes(fileKey, screens.map { it.path("id").asText() }) }
                .onSuccess { whole ->
                    val byId = whole.nodes.associateBy { it.id }
                    screens = screens.map { byId[it.path("id").asText()]?.tree ?: it }
                }.onFailure { notes += "the screens could not be read whole (${it.message}); their outlines stop at the page" }
        }
        val renders = render(fileKey, screens, limits.screensPerRender, notes)

        val stem = "$fileKey-${(nodeId ?: "file").replace(':', '-')}"
        val name = read.fileName ?: fileKey
        val onBoard = screens.size > 1 || screens.first().path("id").asText() != linked.first().path("id").asText()
        val lines =
            mutableListOf(
                "# $name" + if (nodeId != null) " — $what" else "",
                "",
                "> Loaded from Figma by the collector on ${now()}: $reason",
                "",
                "| Field | Value |",
                "|---|---|",
                "| Figma | [$name](${link.ref}) |",
                "| Version | ${read.version ?: "?"} |",
            )
        if (onBoard) {
            lines += "| Screens | ${screens.size}, each rendered and outlined on its own, top to bottom and left to right as they sit on $what |"
        }
        lines += ""
        val outline = sources.figma().outline
        for (screen in screens) {
            val id = screen.path("id").asText()
            val title = screen.path("name").asText("frame")
            val picture = renders[id]?.let { url -> picture(url, dir, stem, title, id, notes) }
            lines += listOf("## ${typeTitle(screen.path("type").asText("FRAME"))}: $title ($id)", "")
            picture?.let { lines += listOf("![$title](<$it>)", "") }
            lines += listOf("```text", FigmaExtract.describe(FigmaNode(id, screen), outline), "```", "")
        }
        if (split.notes.isNotEmpty()) {
            lines += listOf("## Texts on $what, beside the screens", "", "```text")
            lines += split.notes.map { FigmaExtract.describe(FigmaNode(it.path("id").asText(), it), outline) }
            lines += listOf("```", "")
        }
        if (notes.isNotEmpty()) lines += listOf("## Not loaded", "") + notes.map { "- $it" } + ""
        val path = folder.writeText(dir, "sources/figma/$stem.md", lines.joinToString("\n"))
        val title = "$name — " + (if (nodeId != null) what else "the first page") + if (onBoard) ", ${screens.size} screen(s)" else ""
        recorder.loaded(link.sourceId, SourceItemKind.FIGMA, title, link.ref, path, reason, revision = read.version)
    }

    /** Screen id → a temporary URL Figma put its PNG at; a rate limit that outlasted the gate's wait refuses the rest too. */
    private fun render(
        fileKey: String,
        screens: List<JsonNode>,
        perCall: Int,
        notes: MutableList<String>,
    ): Map<String, String> {
        val renders = mutableMapOf<String, String>()
        var refusal: Exception? = null
        var unrendered = 0
        for (batch in screens.chunked(perCall)) {
            if (refusal != null && rateLimited(refusal)) {
                unrendered += batch.size
                continue
            }
            try {
                renders += figma.renderPngUrls(fileKey, batch.map { it.path("id").asText() })
            } catch (e: Exception) {
                refusal = e
                unrendered += batch.size
            }
        }
        refusal?.let { notes += "$unrendered of ${screens.size} screen(s) not rendered (${it.message}); their outlines are below" }
        return renders
    }

    /** The render of one screen, saved beside the design's file; its path relative to that file, or null with a note. */
    private fun picture(
        url: String,
        dir: Path,
        stem: String,
        title: String,
        id: String,
        notes: MutableList<String>,
    ): String? =
        try {
            // The node id keeps apart the states of one screen, which designers name alike.
            val file = SnapshotFolder.safeName("$title-${id.replace(':', '-')}.png", "frame-${id.replace(':', '-')}.png")
            // Never through a link a session left at the target: the snapshot is in a tree sessions write in.
            Files.write(
                folder.target(dir, "sources/figma/$stem-files/$file"),
                figma.download(url),
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS,
            )
            "$stem-files/$file"
        } catch (e: Exception) {
            notes += "the render of $title ($id) could not be downloaded (${e.message})"
            null
        }

    private fun rateLimited(error: Exception): Boolean =
        error is HttpClientErrorException.TooManyRequests || error.message.orEmpty().contains("rate limit (429)")

    private fun now(): String = MINUTE.format(Instant.now())

    private companion object {
        val MINUTE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC)

        /** `figma:<file>:<node>` → the file key, and the node id or null for a link to the whole file. */
        fun figmaIds(sourceId: String): Pair<String, String?> {
            val parts = sourceId.split(":", limit = 3)
            return parts[1] to parts.getOrNull(2)?.takeIf { it != "file" }
        }

        /** Python's `str.title()` of a Figma node type: `COMPONENT_SET` → `Component_Set`. */
        fun typeTitle(type: String): String = type.split("_").joinToString("_") { it.lowercase().replaceFirstChar(Char::uppercase) }
    }
}
