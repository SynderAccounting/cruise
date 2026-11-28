package com.synder.cruise.delivery.service

import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The label picker's data source. This Jira has ~600 labels, so the settings field cannot hand the operator
 * one flat list and hope — it needs search, and pages small enough to fetch as they scroll.
 *
 * Jira's own `/label` endpoint offers neither: it lists everything, ordered, with no query. So the catalog
 * holds the list for a while and does the searching itself — one Jira read per cache window instead of one
 * per keystroke.
 */
class JiraLabelCatalogTest {
    private val labels =
        listOf("AI", "backend", "dev.testing", "dev.tools", "frontend", "qa.automation", "release", "Testing")

    private fun catalog(
        fetches: MutableList<Int> = mutableListOf(),
        source: () -> List<String> = {
            fetches += 1
            labels
        },
    ) = JiraLabelCatalog(source)

    @Test
    fun `an empty query returns the first page in Jira's own order`() {
        val page = catalog().search(query = null, page = 0, size = 3)

        assertThat(page.items).containsExactly("AI", "backend", "dev.testing")
        assertThat(page.total).isEqualTo(8)
        assertThat(page.hasMore).isTrue()
    }

    @Test
    fun `the last page says there is nothing after it`() {
        val page = catalog().search(query = null, page = 2, size = 3)

        assertThat(page.items).containsExactly("release", "Testing")
        assertThat(page.hasMore).isFalse()
    }

    @Test
    fun `a page past the end is empty rather than an error`() {
        val page = catalog().search(query = null, page = 99, size = 3)

        assertThat(page.items).isEmpty()
        assertThat(page.hasMore).isFalse()
    }

    /** Typing "test" has to find `dev.testing` — a prefix match would not, and that is the label people want. */
    @Test
    fun `search matches anywhere in the label, ignoring case`() {
        val page = catalog().search(query = "TEST", page = 0, size = 10)

        assertThat(page.items).containsExactly("dev.testing", "Testing")
        assertThat(page.total).isEqualTo(2)
    }

    @Test
    fun `search pages too, over the matches only`() {
        val page = catalog().search(query = "dev", page = 1, size = 1)

        assertThat(page.items).containsExactly("dev.tools")
        assertThat(page.total).isEqualTo(2)
        assertThat(page.hasMore).isFalse()
    }

    @Test
    fun `a query nothing matches is an empty page, not the whole list`() {
        val page = catalog().search(query = "nope", page = 0, size = 10)

        assertThat(page.items).isEmpty()
        assertThat(page.total).isZero()
    }

    /** Searching and scrolling must not turn into one Jira request per keystroke. */
    @Test
    fun `the list is fetched once and reused across searches`() {
        val fetches = mutableListOf<Int>()
        val catalog =
            catalog(fetches) {
                fetches += 1
                labels
            }

        catalog.search(query = null, page = 0, size = 3)
        catalog.search(query = "dev", page = 0, size = 3)
        catalog.search(query = "dev", page = 1, size = 3)

        assertThat(fetches).hasSize(1)
    }

    @Test
    fun `a Jira failure answers an empty page instead of breaking the settings screen`() {
        val catalog = JiraLabelCatalog { throw RuntimeException("502 Bad Gateway") }

        val page = catalog.search(query = null, page = 0, size = 10)

        assertThat(page.items).isEmpty()
        assertThat(page.failed).isTrue()
    }

    /** A failure must not be cached as "this Jira has no labels" — the next call tries again. */
    @Test
    fun `a failed fetch is not remembered`() {
        var attempts = 0
        val catalog =
            JiraLabelCatalog {
                attempts += 1
                if (attempts == 1) throw RuntimeException("502") else labels
            }

        assertThat(catalog.search(null, 0, 10).failed).isTrue()
        assertThat(catalog.search(null, 0, 10).items).isNotEmpty()
        assertThat(attempts).isEqualTo(2)
    }

    @Test
    fun `each organization keeps its own labels`() {
        val acme = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme")
        val globex = Tenant(UUID.randomUUID(), UUID.randomUUID(), "globex")
        val catalog = JiraLabelCatalog { if (TenantContext.get() == acme) listOf("acme-label") else listOf("globex-label") }

        assertThat(TenantContext.run(acme) { catalog.search(query = null, page = 0, size = 10).items }).containsExactly("acme-label")
        assertThat(TenantContext.run(globex) { catalog.search(query = null, page = 0, size = 10).items }).containsExactly("globex-label")
    }

    /** A project may have a Jira of its own: what one project's Jira lists is never another project's picker. */
    @Test
    fun `each project's labels are its own Jira's`() {
        val web = Tenant(UUID.randomUUID(), UUID.randomUUID())
        val api = Tenant(web.orgId, UUID.randomUUID())
        val fetches = mutableListOf<Int>()
        val catalog =
            catalog(fetches) {
                fetches += 1
                listOf(if (TenantContext.get() == web) "web-label" else "api-label")
            }

        assertThat(TenantContext.run(web) { catalog.search(null, 0, 10).items }).containsExactly("web-label")
        assertThat(TenantContext.run(api) { catalog.search(null, 0, 10).items }).containsExactly("api-label")
        assertThat(TenantContext.run(web) { catalog.search(null, 0, 10).items }).containsExactly("web-label")
        assertThat(fetches).hasSize(2)
    }
}
