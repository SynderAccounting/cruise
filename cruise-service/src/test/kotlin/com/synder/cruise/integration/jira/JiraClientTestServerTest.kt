package com.synder.cruise.integration.jira

import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class JiraClientTestServerTest {
    private val mapper = ObjectMapper()

    @Test
    fun `parseTestServer reads a single-select value node`() {
        val node = mapper.readTree("""{"value":"Stage-1","id":"10001"}""")
        assertEquals("Stage-1", JiraClient.parseTestServer(node))
    }

    @Test
    fun `parseTestServer reads a free-text node`() {
        val node = mapper.readTree(""""Stage-2"""")
        assertEquals("Stage-2", JiraClient.parseTestServer(node))
    }

    @Test
    fun `parseTestServer returns null for null, missing, and blank`() {
        assertNull(JiraClient.parseTestServer(null))
        assertNull(JiraClient.parseTestServer(mapper.readTree("null")))
        assertNull(JiraClient.parseTestServer(mapper.readTree(""""   """")))
    }
}
