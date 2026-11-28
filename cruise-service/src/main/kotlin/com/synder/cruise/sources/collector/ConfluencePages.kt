package com.synder.cruise.sources.collector

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.integration.confluence.ConfluenceClient
import com.synder.cruise.sources.ConfluenceSourceConfig
import com.synder.cruise.sources.collector.domain.SourceItemKind
import com.synder.cruise.sources.render.AdfMarkdown
import com.synder.cruise.sources.render.JsonMarkdown
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import org.springframework.stereotype.Component

/**
 * A Confluence page → `sources/confluence/<id>-<slug>.md` — the analyst agent's `confluence_page`, in Cruise: its body
 * from ADF without losing anything, its images saved beside it in `<stem>-files/` up to the section's limits and shown
 * where the page has them, its other attachments listed. What cannot be loaded is recorded on its item, with the reason.
 */
@Component
class ConfluencePages(
    private val confluence: ConfluenceClient,
    private val folder: SnapshotFolder,
) {
    private val mapper = ObjectMapper()

    fun load(
        link: TicketLink,
        reason: String,
        dir: Path,
        recorder: SnapshotRecorder,
        config: ConfluenceSourceConfig,
    ) {
        val id = link.sourceId.removePrefix(PREFIX)
        val page =
            try {
                confluence.page(id)
            } catch (e: Exception) {
                recorder.notLoaded(
                    link.sourceId,
                    SourceItemKind.CONFLUENCE_PAGE,
                    link.ref,
                    link.ref,
                    reason,
                    "Confluence refused page $id: ${e.message}",
                )
                return
            }
        if (config.excludes) {
            // Before anything of the page is kept — not its title either: what lies under an excluded part is private.
            val excluded =
                try {
                    excluded(page, config)
                } catch (e: Exception) {
                    val problem = "not taken: where page $id lies could not be told (${e.message}), and sources.confluence.exclude keeps parts out"
                    recorder.notLoaded(link.sourceId, SourceItemKind.CONFLUENCE_PAGE, link.ref, link.ref, reason, problem)
                    return
                }
            if (excluded) {
                val problem = "not taken: it lies under a part of Confluence that sources.confluence.exclude keeps out"
                recorder.notLoaded(link.sourceId, SourceItemKind.CONFLUENCE_PAGE, link.ref, link.ref, reason, problem)
                return
            }
        }
        val title = page.path("title").asText().ifBlank { id }
        val stem = "$id-${slug(title)}"
        val notes = mutableListOf<String>()
        val files = files(id, stem, dir, config, notes)
        val byFileId = files.filter { it.link != null && it.fileId != null }.associate { it.fileId!! to (it.title to it.link!!) }
        val byTitle = files.filter { it.link != null }.associate { it.title to (it.title to it.link!!) }
        val adf = AdfMarkdown(headingOffset = 1) { attrs -> byFileId[attrs.path("id").asText()] ?: byTitle[attrs.path("alt").asText()] }
        val body =
            page
                .path("body")
                .path("atlas_doc_format")
                .path("value")
                .textValue()
        val content =
            body
                ?.let {
                    runCatching { adf.render(mapper.readTree(it)) }.getOrElse {
                        notes += "the page body could not be parsed"
                        ""
                    }
                }.orEmpty()
        if (adf.unknown.isNotEmpty()) notes += "rendered from their children, not knowing the node types: ${adf.unknown.joinToString(", ")}"
        val url = confluence.pageUrl(page)
        val version = page.path("version")
        val lines =
            mutableListOf(
                "# $title",
                "",
                "> Loaded from Confluence by the collector on ${MINUTE.format(Instant.now())}: $reason",
                "",
                "| Field | Value |",
                "|---|---|",
                "| Confluence | [${cell(title)}]($url) |",
                "| Version | ${version.path("number").asText("?")}, ${version.path("createdAt").asText().take(DAY)} |",
                "",
                "## Content",
                "",
                content.ifEmpty { "_Empty._" },
                "",
            )
        if (files.isNotEmpty()) {
            lines += listOf("## Attachments", "")
            lines += files.map { file -> file.link?.let { "- [${file.title}](<$it>)" } ?: "- ${file.title} — ${file.problem}" }
            lines += ""
        }
        if (notes.isNotEmpty()) lines += listOf("## Not loaded", "") + notes.map { "- $it" } + ""
        val path = folder.writeText(dir, "sources/confluence/$stem.md", JsonMarkdown.cap(lines.joinToString("\n"), config.fileChars))
        recorder.loaded(link.sourceId, SourceItemKind.CONFLUENCE_PAGE, title, url, path, reason, revision = version.path("number").asText(null))
    }

    /**
     * Whether [page] is in a space [config] keeps out, or is — or lies under — a page or folder it keeps out, read up its
     * parents. Throws when that cannot be told.
     */
    private fun excluded(
        page: JsonNode,
        config: ConfluenceSourceConfig,
    ): Boolean {
        if (config.excludedSpaces.isNotEmpty()) {
            val spaceId =
                page
                    .path("spaceId")
                    .takeUnless { it.isMissingNode || it.isNull }
                    ?.asText()
                    ?.takeIf { it.isNotBlank() }
                    ?: error("Confluence gave no space for it")
            if (confluence.spaceKeyOf(spaceId).lowercase() in config.excludedSpaces) return true
        }
        val excluded = config.excludedIds
        if (excluded.isEmpty()) return false
        if (page.path("id").asText() in excluded) return true
        var parent = ConfluenceClient.parentIn(page)
        var levels = 0
        while (parent != null) {
            if (parent.first in excluded) return true
            check(++levels <= MAX_DEPTH) { "it lies more than $MAX_DEPTH levels deep" }
            parent = confluence.parentOf(parent.second, parent.first)
        }
        return false
    }

    /** One attachment of a page: its title, and either where its copy is — relative to the page's file — or why there is none. */
    private data class PageFile(
        val title: String,
        val fileId: String?,
        val link: String? = null,
        val problem: String? = null,
    )

    /** The page's images, saved beside its file; other attachments are listed only. */
    private fun files(
        id: String,
        stem: String,
        dir: Path,
        config: ConfluenceSourceConfig,
        notes: MutableList<String>,
    ): List<PageFile> {
        val listed =
            try {
                confluence.attachments(id, LISTED)
            } catch (e: Exception) {
                notes += "attachments could not be listed (${e.message})"
                return emptyList()
            }
        val used = mutableSetOf<String>()
        var saved = 0
        val files =
            listed.map { attachment ->
                val title = attachment.path("title").asText().ifBlank { attachment.path("id").asText("attachment") }
                val file = PageFile(title, attachment.path("fileId").textValue())
                when {
                    !attachment.path("mediaType").asText().startsWith("image/") -> file.copy(problem = "listed only: not an image")
                    saved >= config.images.maxCount -> file.copy(problem = "not taken: a page keeps its first ${config.images.maxCount} images")
                    attachment
                        .path(
                            "fileSize",
                        ).asLong() > config.images.maxBytes -> file.copy(problem = "skipped: over ${size(config.images.maxBytes)}")
                    attachment.path("downloadLink").textValue() == null -> file.copy(problem = "not downloaded: Confluence gave no link to it")
                    else -> {
                        val name =
                            SnapshotFolder.safeName(title, "image-${attachment.path("id").asText()}").let {
                                if (used.add(it)) it else "${used.size}-$it".also(used::add)
                            }
                        val relative = "$stem-files/$name"
                        try {
                            confluence.download(attachment.path("downloadLink").asText()) { input ->
                                folder.copy(dir, "sources/confluence/$relative", input, config.images.maxBytes)
                            }
                            saved++
                            file.copy(link = relative)
                        } catch (e: TooLarge) {
                            file.copy(problem = "skipped: over ${size(e.limit)}")
                        } catch (e: Exception) {
                            file.copy(problem = "not downloaded (${e.message})")
                        }
                    }
                }
            }
        if (listed.size >= LISTED) notes += "only the first $LISTED attachments were looked at"
        return files
    }

    private fun slug(title: String): String =
        title
            .lowercase()
            .replace(NOT_SLUG, "-")
            .trim('-')
            .take(SLUG)
            .trim('-')
            .ifEmpty { "page" }

    private fun cell(value: String): String = value.replace("|", "\\|").replace("\n", " ")

    private fun size(bytes: Long): String = if (bytes % MIB == 0L) "${bytes / MIB} MB" else "$bytes bytes"

    companion object {
        /** A page's source id: `confluence:<page id>`. */
        const val PREFIX = "confluence:"
        private const val LISTED = 100

        /** How far up a page's parents are read before the portal gives up telling where it lies. */
        private const val MAX_DEPTH = 50
        private const val SLUG = 60
        private const val DAY = 10
        private const val MIB = 1024L * 1024L
        private val NOT_SLUG = Regex("[^a-z0-9]+")
        private val MINUTE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC)
    }
}
