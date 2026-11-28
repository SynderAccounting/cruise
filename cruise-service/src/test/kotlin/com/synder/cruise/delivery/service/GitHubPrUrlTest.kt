package com.synder.cruise.delivery.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class GitHubPrUrlTest {
    @Test
    fun `parses org, repo and number`() {
        val r = GitHubPrUrl.parse("https://github.com/acme-org/backend/pull/123")
        assertEquals("acme-org", r?.org)
        assertEquals("backend", r?.repo)
        assertEquals(123, r?.number)
    }

    @Test
    fun `parses a url embedded in surrounding text`() {
        val r = GitHubPrUrl.parse("PR opened: https://github.com/Org/repo-name/pull/7 done")
        assertEquals("Org", r?.org)
        assertEquals("repo-name", r?.repo)
        assertEquals(7, r?.number)
    }

    @Test
    fun `returns null for non-PR urls and null input`() {
        assertNull(GitHubPrUrl.parse("https://github.com/x/y/issues/9"))
        assertNull(GitHubPrUrl.parse("nonsense"))
        assertNull(GitHubPrUrl.parse(null))
    }
}
