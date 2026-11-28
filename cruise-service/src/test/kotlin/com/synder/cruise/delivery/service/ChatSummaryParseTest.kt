package com.synder.cruise.delivery.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChatSummaryParseTest {
    @Test
    fun `parses a plain JSON object`() {
        val s = ChatSessionRunner.parseSummary("""{"title":"Add X","description":"Do the thing."}""")
        assertEquals("Add X", s.title)
        assertEquals("Do the thing.", s.description)
    }

    @Test
    fun `parses JSON wrapped in prose and code fences`() {
        val raw = "Here you go:\n```json\n{\"title\": \"Fix Y\", \"description\": \"Because reasons.\"}\n```\n"
        val s = ChatSessionRunner.parseSummary(raw)
        assertEquals("Fix Y", s.title)
        assertEquals("Because reasons.", s.description)
    }

    @Test
    fun `falls back to first line as title when there is no JSON`() {
        val s = ChatSessionRunner.parseSummary("# My idea\n\nSome details here.")
        assertEquals("My idea", s.title)
        assertTrue(s.description.contains("Some details here."))
    }
}
