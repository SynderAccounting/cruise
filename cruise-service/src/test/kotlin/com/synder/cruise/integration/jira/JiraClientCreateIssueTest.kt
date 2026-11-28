package com.synder.cruise.integration.jira

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class JiraClientCreateIssueTest {
    @Test
    fun `buildCreateIssuePayload nests fields with ADF description and merges extraFields`() {
        val payload =
            JiraClient.buildCreateIssuePayload(
                projectKey = "AIS",
                summary = "Fix export",
                description = "It crashes",
                issueType = "Task",
                extraFields = mapOf("priority" to mapOf("name" to "High")),
            )

        @Suppress("UNCHECKED_CAST")
        val fields = payload["fields"] as Map<String, Any?>
        assertEquals(mapOf("key" to "AIS"), fields["project"])
        assertEquals("Fix export", fields["summary"])
        assertEquals(mapOf("name" to "Task"), fields["issuetype"])
        assertEquals(mapOf("name" to "High"), fields["priority"])

        @Suppress("UNCHECKED_CAST")
        val desc = fields["description"] as Map<String, Any?>
        assertEquals("doc", desc["type"])
        assertEquals(1, desc["version"])
    }
}
