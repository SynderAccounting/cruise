package com.synder.cruise.integration.jira

import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class JiraClientStatusesTest {
    @Test
    fun `parseProjectStatuses flattens across issue types, dedupes case-insensitively, sorts`() {
        val json =
            """
            [
              {"id":"1","name":"Task","statuses":[{"name":"To Do"},{"name":"In Progress"},{"name":"Done"}]},
              {"id":"2","name":"Bug","statuses":[{"name":"In Progress"},{"name":"QUEUED FOR TEST"}]}
            ]
            """.trimIndent()
        val nodes = ObjectMapper().readTree(json).toList()

        val result = JiraClient.parseProjectStatuses(nodes)

        assertEquals(listOf("Done", "In Progress", "QUEUED FOR TEST", "To Do"), result)
    }

    @Test
    fun `parseProjectIssueTypes returns distinct sorted type names`() {
        val json = """[{"name":"Task","statuses":[]},{"name":"Bug","statuses":[]},{"name":"Task","statuses":[]}]"""
        val nodes = ObjectMapper().readTree(json).toList()
        assertEquals(listOf("Bug", "Task"), JiraClient.parseProjectIssueTypes(nodes))
    }
}
