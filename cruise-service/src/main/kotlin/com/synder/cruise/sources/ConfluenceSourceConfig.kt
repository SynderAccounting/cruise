package com.synder.cruise.sources

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.integration.confluence.ConfluenceLinks

/**
 * Where the portal reads Confluence pages, and how much of each. Off until [enabled]. The account is `CONFLUENCE_EMAIL`
 * and `CONFLUENCE_TOKEN` — a token of its own that only reads, never the Jira one.
 *
 * A link on [siteUrl] — the site people open — is a page. [apiUrl] is where the calls go: the site itself for a classic
 * token, Atlassian's gateway (`https://api.atlassian.com/ex/confluence/<cloudId>`) for a token with scopes. [exclude] keeps
 * parts of the site out of every snapshot: a whole space, or a page or a folder and everything under it.
 */
data class ConfluenceSourceConfig(
    val enabled: Boolean,
    val siteUrl: String,
    val apiUrl: String,
    /** Pages a snapshot loads from the ticket's links; past it a link is named, not tried. */
    val pagesPerSnapshot: Int,
    /** The images a page keeps beside its file; other attachments are listed only. */
    val images: AttachmentLimits,
    /** How long a page's file may run; past it the file is cut, saying how long the page was. */
    val fileChars: Int,
    val retry: RetryPolicy,
    /**
     * What no snapshot takes — private parts of the site: links to spaces, which keep out all of a space, and links to
     * pages or folders, or their ids, which keep out the page or the folder and everything under it.
     */
    val exclude: List<String> = emptyList(),
) {
    /** The content ids [exclude] names — its pages and folders. */
    val excludedIds: Set<String> by lazy { exclude.mapNotNull(ConfluenceLinks::contentIdOf).toSet() }

    /** The keys of the spaces [exclude] names, in lower case: a space key is compared without its case. */
    val excludedSpaces: Set<String> by lazy {
        exclude.filter { ConfluenceLinks.contentIdOf(it) == null }.mapNotNull { ConfluenceLinks.spaceKeyOf(it)?.lowercase() }.toSet()
    }

    /** Whether anything is kept out. */
    val excludes: Boolean get() = excludedIds.isNotEmpty() || excludedSpaces.isNotEmpty()

    internal fun toJson(): Map<String, Any> =
        linkedMapOf<String, Any>(
            "enabled" to enabled,
            "siteUrl" to siteUrl,
            "apiUrl" to apiUrl,
            "pagesPerSnapshot" to pagesPerSnapshot,
            "images" to images.toJson(),
            "fileChars" to fileChars,
            "retry" to retry.toJson(),
        ).apply { if (exclude.isNotEmpty()) put("exclude", exclude) }

    internal companion object {
        fun parse(
            json: String,
            mapper: ObjectMapper,
        ): ConfluenceSourceConfig =
            ConfigReader.read(SourceSettingKeys.CONFLUENCE, json, mapper) {
                val config =
                    ConfluenceSourceConfig(
                        enabled = bool("enabled"),
                        siteUrl = url("siteUrl"),
                        apiUrl = url("apiUrl"),
                        pagesPerSnapshot = int("pagesPerSnapshot", 0..50),
                        images =
                            obj("images") {
                                AttachmentLimits(maxCount = int("maxCount", 0..100), maxBytes = long("maxBytes", 1L..104_857_600L))
                            },
                        fileChars = int("fileChars", 1_000..10_000_000),
                        retry = obj("retry") { RetryPolicy.read(this) },
                        exclude = optional("exclude") { texts(it) }.orEmpty(),
                    )
                config.exclude.forEachIndexed { index, entry ->
                    val link = entry.startsWith("http")
                    val names = ConfluenceLinks.contentIdOf(entry) != null || (link && ConfluenceLinks.spaceKeyOf(entry) != null)
                    if (!names || (link && !ConfluenceLinks.onSite(entry, config.siteUrl))) {
                        problem("exclude[$index]", "must be a link to a space, a page or a folder of ${config.siteUrl}, or a page or folder id")
                    }
                }
                config
            }
    }
}
