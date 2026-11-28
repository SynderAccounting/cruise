package com.synder.cruise.delivery.service

import com.synder.cruise.integration.figma.FigmaClient
import com.synder.cruise.integration.figma.FigmaExtract
import com.synder.cruise.integration.figma.FigmaLinks
import com.synder.cruise.integration.figma.FigmaRef
import com.synder.cruise.shared.files.AgentFiles
import com.synder.cruise.sources.SourceSettings
import com.synder.cruise.tenancy.TenantContext
import java.io.File
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Reads the designs a ticket links to.
 *
 * The portal fetches them rather than the agent, for the same reason it fetches Jira attachments: an
 * external agent has no credentials of ours and never will, and a local session should not be the only
 * executor that can see the mock-up. What comes back joins the ticket's attachments on disk, so both
 * executors receive it through machinery that already exists.
 *
 * Renders are cached on disk under the file's Figma version. Rendering is the slow, rate-limited half of
 * that API, and re-running a phase — or walking the second repository of a multi-repo task — must not
 * pay for it twice. A version in the path also means a design edited mid-task lands as a new file rather
 * than silently overwriting the one the agent already looked at.
 */
@Component
class FigmaDesignReader(
    private val figmaClient: FigmaClient,
    private val jiraImageStore: JiraImageStore,
    private val sources: SourceSettings,
) {
    companion object {
        /**
         * Where design renders sit in the attachment numbering. Jira's own attachments count up from 0
         * and never reach three digits; starting here keeps the two sets apart in one directory, which
         * is what lets the agent API serve both through the same indexed endpoint.
         */
        const val INDEX_BASE = 900
    }

    /**
     * One instance per portal: the reader is a singleton, so every phase shares what any of them read. Its limits are
     * `sources.figma`'s, read on every use.
     */
    private val cache =
        DesignCache(
            ttlMs = { sources.figma().cache.ttlMinutes * 60_000L },
            maxEntries = { sources.figma().cache.maxEntries },
        )

    /**
     * Every design linked from [texts], fetched into the same directory as [issueKey]'s attachments.
     *
     * Never throws: a mock-up the portal could not read is a worse prompt, not a failed phase.
     */
    fun read(
        issueKey: String,
        root: String,
        vararg texts: String?,
    ): FigmaDesigns {
        val refs = FigmaLinks.find(*texts)
        if (refs.isEmpty()) return FigmaDesigns(note = "Figma: no design links in the ticket.")
        if (!figmaClient.isConfigured()) {
            return FigmaDesigns(
                note = "Figma: ${refs.size} design link(s) in the ticket, but no Figma token is configured — none were read.",
            )
        }

        // More frames than a prompt can carry usefully — and Figma renders them one HTTP call each: `sources.figma` caps it.
        val maxFrames = sources.figma().render.framesPerTask
        val blocks = mutableListOf<String>()
        val images = mutableListOf<String>()
        val failed = mutableListOf<String>()
        var frames = 0

        for (ref in refs) {
            if (frames >= maxFrames) break
            try {
                val design = describedDesign(ref)
                if (design.frames.isEmpty()) {
                    failed += "${ref.url} (nothing at that link — the file may not be shared with the portal's Figma account)"
                    continue
                }
                val take = design.frames.take(maxFrames - frames)
                frames += take.size
                val rendered = renderAll(issueKey, root, ref, design.version, take.map { it.id })
                images += rendered.values
                take.forEach { frame ->
                    val picture = rendered[frame.id]?.let { File(it).name }
                    blocks +=
                        buildString {
                            appendLine("### ${frame.name} — ${design.fileName ?: "Figma"} (${ref.url})")
                            picture?.let { appendLine("Rendered as the attached image `$it`.") }
                            appendLine()
                            appendLine(frame.outline)
                        }.trimEnd()
                }
            } catch (e: Exception) {
                logger.warn { "figma: could not read ${ref.url} for $issueKey: ${e.message}" }
                failed += "${ref.url} (${e.message ?: e.javaClass.simpleName})"
            }
        }

        return FigmaDesigns(
            imagePaths = images,
            text = blocks.joinToString("\n\n").ifBlank { null },
            note = note(refs.size, blocks.size, images.size, failed),
        )
    }

    /**
     * What is behind [ref], from the cache when a recent phase already asked. Only an answer with frames
     * in it is remembered: a refusal or an unshared file must stay a fresh question, because the usual
     * cure — sharing the file, the rate limit window rolling over — happens outside the portal.
     */
    private fun describedDesign(ref: FigmaRef): CachedDesign {
        // Per project: one with a Figma token of its own may not see the file another project's token reads.
        val key = "${TenantContext.cacheScope()}|${ref.fileKey}#${ref.nodeId ?: "top"}"
        cache.get(key)?.let { return it }
        val fetched = if (ref.nodeId != null) figmaClient.nodes(ref.fileKey, listOf(ref.nodeId)) else figmaClient.topLevelFrames(ref.fileKey)
        val design =
            CachedDesign(
                fileName = fetched.fileName,
                version = fetched.version,
                frames =
                    fetched.nodes.map { node ->
                        CachedFrame(
                            id = node.id,
                            name = node.tree["name"]?.asText()?.takeIf { it.isNotBlank() } ?: node.id,
                            outline = FigmaExtract.describe(node, sources.figma().outline),
                        )
                    },
            )
        if (design.frames.isNotEmpty()) cache.put(key, design)
        return design
    }

    /** Renders the nodes that are not already on disk, and returns node id → file path for all of them. */
    private fun renderAll(
        issueKey: String,
        root: String,
        ref: FigmaRef,
        version: String?,
        nodeIds: List<String>,
    ): Map<String, String> {
        val project = jiraImageStore.projectRoot()
        val dir = AgentFiles.ensureDir(jiraImageStore.dirFor(root, issueKey), project)
        val fileOf = { nodeId: String -> File(dir, name(ref.fileKey, nodeId, version)) }
        val missing = nodeIds.filterNot { AgentFiles.isFile(fileOf(it), project) }
        val urls = if (missing.isEmpty()) emptyMap() else figmaClient.renderPngUrls(ref.fileKey, missing)
        return nodeIds
            .mapNotNull { nodeId ->
                val target = fileOf(nodeId)
                if (AgentFiles.isFile(target, project)) return@mapNotNull nodeId to target.absolutePath
                val url = urls[nodeId] ?: return@mapNotNull null
                val bytes =
                    try {
                        figmaClient.download(url)
                    } catch (e: Exception) {
                        logger.warn { "figma: download failed for $nodeId of ${ref.fileKey}: ${e.message}" }
                        return@mapNotNull null
                    }
                if (bytes.isEmpty()) return@mapNotNull null
                AgentFiles.writeBytes(target, project, bytes)
                nodeId to target.absolutePath
            }.toMap()
    }

    /**
     * `<index>-figma-<file>-<node>-<version>.png`. The leading index is what the attachment endpoint
     * addresses a file by; the rest is human-readable and carries the version that makes it a cache key.
     */
    private fun name(
        fileKey: String,
        nodeId: String,
        version: String?,
    ): String {
        val index = INDEX_BASE + (fileKey + nodeId).hashCode().mod(90)
        val safeNode = nodeId.replace(':', '-')
        val stamp = version?.take(12) ?: "unversioned"
        return "$index-figma-${fileKey.take(8)}-$safeNode-$stamp.png"
    }

    private fun note(
        linked: Int,
        described: Int,
        rendered: Int,
        failed: List<String>,
    ): String =
        buildString {
            append("Figma: $linked design link(s) in the ticket, $described frame(s) read, $rendered rendered to images.")
            if (failed.isNotEmpty()) append(" Could not read: ${failed.joinToString("; ")}.")
        }
}
