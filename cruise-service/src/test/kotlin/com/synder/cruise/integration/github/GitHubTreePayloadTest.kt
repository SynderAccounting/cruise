package com.synder.cruise.integration.github

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The one commit a branch is created with: every document a regular file, on top of the base branch's tree. */
class GitHubTreePayloadTest {
    @Test
    fun `every file becomes a regular blob on top of the base tree`() {
        val payload = GitHubClient.treePayload("base123", linkedMapOf("docs/ACME-1/research.md" to "# R", "docs/ACME-1/plan.md" to "# P"))

        assertEquals("base123", payload["base_tree"])
        assertEquals(
            listOf(
                mapOf("path" to "docs/ACME-1/research.md", "mode" to "100644", "type" to "blob", "content" to "# R"),
                mapOf("path" to "docs/ACME-1/plan.md", "mode" to "100644", "type" to "blob", "content" to "# P"),
            ),
            payload["tree"],
        )
    }
}
