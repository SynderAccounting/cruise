package com.synder.cruise.delivery.service

import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.tenancy.TenantContext
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Searchable, paged access to this Jira's labels.
 *
 * Jira's `/label` endpoint takes no query: it lists every label there is, ordered, page by page — around 600
 * of them here. A settings field cannot usefully offer that as one list, and asking Jira again per keystroke
 * would be one request per typed character for a list that changes about never. So the whole list is held for
 * a short window and searched here, which is also what makes paging over *matches* possible at all.
 */
@Component
class JiraLabelCatalog(
    private val source: () -> List<String>,
) {
    /** The one Spring uses; the lambda constructor above is what the tests hand a fake list to. */
    @Autowired
    constructor(jiraClient: JiraClient) : this({ jiraClient.getLabels() })

    private data class Cached(
        val labels: List<String>,
        val at: Instant,
    )

    /** Lists by project: a project may have a Jira of its own ([TenantContext.cacheScope]). */
    private val cached = ConcurrentHashMap<String, Cached>()

    fun search(
        query: String?,
        page: Int,
        size: Int,
    ): JiraLabelPage {
        val all =
            try {
                labels()
            } catch (e: Exception) {
                // Never cached: a 502 is not evidence that this Jira has no labels, and remembering it as an
                // empty list would leave the picker permanently blank until a restart.
                logger.warn { "Jira labels unavailable: ${e.message}" }
                return JiraLabelPage(items = emptyList(), total = 0, hasMore = false, failed = true)
            }
        val needle = query?.trim()?.takeIf { it.isNotEmpty() }
        val matches = if (needle == null) all else all.filter { it.contains(needle, ignoreCase = true) }
        val from = (page.coerceAtLeast(0)) * size.coerceIn(1, MAX_PAGE_SIZE)
        val window = matches.drop(from).take(size.coerceIn(1, MAX_PAGE_SIZE))
        return JiraLabelPage(
            items = window,
            total = matches.size,
            hasMore = from + window.size < matches.size,
        )
    }

    private fun labels(): List<String> {
        val scope = TenantContext.cacheScope()
        val hit = cached[scope]
        if (hit != null && Duration.between(hit.at, Instant.now()) < TTL) return hit.labels
        val fresh = source()
        cached[scope] = Cached(fresh, Instant.now())
        return fresh
    }

    companion object {
        /** Long enough that typing and scrolling cost one Jira read; short enough that a new label shows up. */
        private val TTL = Duration.ofMinutes(10)
        private const val MAX_PAGE_SIZE = 100
    }
}
