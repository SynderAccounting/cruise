package com.synder.cruise.integration.jira

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What the card shows when Jira refuses a transition — the validator's words, not the wire format. */
class JiraErrorTextTest {
    @Test
    fun `unwraps a workflow validator's own words`() {
        val raw =
            "[Jira] transitionIssue failed (400 BAD_REQUEST): " +
                """{"errorMessages":["Check migration/config changes, notes for QA, check integrations"],"errors":{}}"""
        assertEquals("Check migration/config changes, notes for QA, check integrations", jiraErrorText(raw))
    }

    @Test
    fun `names the fields a transition screen requires`() {
        val raw =
            "[Jira] transitionIssue failed (400 BAD_REQUEST): " +
                """{"errorMessages":[],"errors":{"customfield_10001":"Notes for QA is required."}}"""
        assertEquals("customfield_10001: Notes for QA is required.", jiraErrorText(raw))
    }

    @Test
    fun `combines the messages and the field errors`() {
        val raw =
            """{"errorMessages":["Validator failed"],"errors":{"customfield_1":"required","customfield_2":"required"}}"""
        val text = jiraErrorText(raw)
        assertTrue(text.contains("Validator failed"), text)
        assertTrue(text.contains("customfield_1: required"), text)
        assertTrue(text.contains("customfield_2: required"), text)
    }

    @Test
    fun `falls back to the sentence when there is no JSON to unwrap`() {
        assertEquals(
            "Cannot transition ACME-1 to 'QUEUED FOR TEST' — transition not available",
            jiraErrorText("[Jira] Cannot transition ACME-1 to 'QUEUED FOR TEST' — transition not available"),
        )
    }

    @Test
    fun `falls back when the JSON carries no message`() {
        val raw = "[Jira] transitionIssue failed (401 UNAUTHORIZED): {}"
        val text = jiraErrorText(raw)
        assertTrue(text.contains("401"), text)
        assertTrue(!text.startsWith("[Jira]"), text)
    }

    @Test
    fun `survives a null or blank message`() {
        assertEquals("Jira gave no reason", jiraErrorText(null))
        assertEquals("Jira gave no reason", jiraErrorText("   "))
    }
}
