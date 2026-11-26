package com.synder.cruise.integration.figma

import java.net.URLDecoder

/**
 * Finds Figma links in whatever a ticket happens to contain — the description, a comment, one of the
 * mapped context fields.
 *
 * Three URL shapes are in circulation and all of them turn up in real tickets: the original `/file/`,
 * today's `/design/`, and `/proto/` when somebody shares the prototype instead of the canvas. All three
 * carry the same file key in the same position, so all three are read.
 *
 * The node id needs translating: a URL writes it `1-23`, the API wants `1:23`. A link copied from the
 * "Copy link to selection" menu always carries one, and it is what keeps a read down to the frame that
 * was meant rather than the whole file.
 */
object FigmaLinks {
    private val URL = Regex("""https?://(?:www\.)?figma\.com/(?:file|design|proto)/([A-Za-z0-9]{10,})[^\s)\]"'>]*""")
    private val NODE = Regex("""[?&]node-id=([^&\s)\]"'>]+)""")

    fun find(vararg texts: String?): List<FigmaRef> =
        texts
            .filterNotNull()
            .flatMap { text -> URL.findAll(text).map { it } }
            .mapNotNull { match ->
                val url = match.value.trimEnd('.', ',', ';')
                val fileKey = match.groupValues[1]
                FigmaRef(fileKey = fileKey, nodeId = nodeIdOf(url), url = url)
            }
            // One frame linked twice — description and comment, say — is one design, not two renders.
            .distinctBy { it.fileKey to it.nodeId }

    /** `node-id=1-23` or the older percent-encoded `1%3A23`, both as the API's `1:23`. */
    internal fun nodeIdOf(url: String): String? {
        val raw = NODE.find(url)?.groupValues?.get(1) ?: return null
        // A broken escape — a link cut short in a paste, `node-id=1%` — is taken as written: Figma then answers that it
        // knows no such node, which the reader reports, instead of the whole ticket's reading failing on one link.
        val decoded = runCatching { URLDecoder.decode(raw, Charsets.UTF_8) }.getOrDefault(raw).trim()
        if (decoded.isEmpty()) return null
        return if (decoded.contains(':')) decoded else decoded.replaceFirst('-', ':')
    }
}
