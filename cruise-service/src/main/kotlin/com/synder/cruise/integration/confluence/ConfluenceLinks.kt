package com.synder.cruise.integration.confluence

import java.math.BigInteger
import java.net.URI
import java.util.Base64

/** What a Confluence Cloud page link looks like — protocol, the same on every site. Which site is the setting's. */
object ConfluenceLinks {
    private val DIGITS = Regex("""\d+""")
    private val PAGES = Regex("""/pages/(\d+)""")
    private val PAGE_ID = Regex("""[?&]pageId=(\d+)""")
    private val TINY = Regex("""/x/([A-Za-z0-9_-]+)""")
    private val FOLDER = Regex("""/folder/(\d+)""")
    private val SPACE = Regex("""/wiki/spaces/([^/?#]+)""")

    /**
     * The page id behind any shape of link Confluence gives a page — `/wiki/spaces/<space>/pages/<id>/<title>`,
     * `?pageId=<id>`, the tiny `/wiki/x/<code>` — or a bare id; null for anything else.
     */
    fun pageIdOf(link: String): String? {
        val text = link.trim()
        if (DIGITS.matches(text)) return text
        PAGES.find(text)?.let { return it.groupValues[1] }
        PAGE_ID.find(text)?.let { return it.groupValues[1] }
        val tiny = TINY.find(text)?.groupValues?.get(1) ?: return null
        // The code is the id's little-endian bytes in base64, '/' and '+' written '-' and '_', trailing 'A's and padding dropped.
        val code = tiny.replace('-', '/').replace('_', '+').let { it + "A".repeat((4 - it.length % 4) % 4) }
        val bytes = runCatching { Base64.getDecoder().decode(code) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return null
        return BigInteger(1, bytes.reversedArray()).toString()
    }

    /** The content id behind a link to a folder — `/wiki/spaces/<space>/folder/<id>` — or to a page ([pageIdOf]); null otherwise. */
    fun contentIdOf(link: String): String? = FOLDER.find(link)?.groupValues?.get(1) ?: pageIdOf(link)

    /** The key of the space a link is in — `/wiki/spaces/<key>/…` — or null for a link that names none, like a tiny one. */
    fun spaceKeyOf(link: String): String? =
        SPACE
            .find(link)
            ?.groupValues
            ?.get(1)
            ?.let { java.net.URLDecoder.decode(it, Charsets.UTF_8) }

    /** A link to a page of the site at [siteUrl]: on its host, under `/wiki/`. */
    fun onSite(
        link: String,
        siteUrl: String,
    ): Boolean {
        val uri = runCatching { URI(link) }.getOrNull() ?: return false
        val site = runCatching { URI(siteUrl) }.getOrNull() ?: return false
        return uri.host != null && uri.host.equals(site.host, ignoreCase = true) && uri.path.orEmpty().startsWith("/wiki/")
    }
}
