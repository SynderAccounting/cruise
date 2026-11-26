package com.synder.cruise.delivery.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PrUrlsTest {
    @Test
    fun `numberOf reads the pull request number`() {
        assertEquals(42, PrUrls.numberOf("https://github.com/org/backend/pull/42"))
    }

    @Test
    fun `numberOf ignores anything after the number`() {
        assertEquals(7, PrUrls.numberOf("https://github.com/org/backend/pull/7/files#diff-1"))
    }

    @Test
    fun `numberOf returns null for null`() {
        assertNull(PrUrls.numberOf(null))
    }

    @Test
    fun `numberOf returns null for a url that is not a pull request`() {
        assertNull(PrUrls.numberOf("https://github.com/org/backend/issues/42"))
    }

    @Test
    fun `lastOfRepo takes the session's own pull request, not one of another repository it printed`() {
        val log =
            """
            reading the sibling change at https://github.com/acme-org/accounting/pull/12
            gh pr create ... https://github.com/acme-org/core/pull/34
            and then mentions https://github.com/acme-org/accounting/pull/13 again
            """.trimIndent()

        assertEquals("https://github.com/acme-org/core/pull/34", PrUrls.lastOfRepo(log, "core"))
    }

    @Test
    fun `lastOfRepo takes the last of the repository's own, which is the one the session opened`() {
        val log = "gh pr list: https://github.com/Org/core/pull/30\ncreated https://github.com/Org/core/pull/31"

        assertEquals("https://github.com/Org/core/pull/31", PrUrls.lastOfRepo(log, "core"))
    }

    @Test
    fun `lastOfRepo matches the repository whole and case-insensitively`() {
        val log = "https://github.com/Org/web/pull/5 and https://github.com/Org/Backend/pull/6)"

        assertEquals("https://github.com/Org/Backend/pull/6", PrUrls.lastOfRepo(log, "backend"))
        assertNull(PrUrls.lastOfRepo(log, "core"))
        assertNull(PrUrls.lastOfRepo(null, "core"))
    }
}
