package com.synder.cruise.integration.jira

import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Parsing for the admin-mapped extra context fields (`delivery.jira-context-fields`). A field can hold
 * anything a Jira admin configured — ADF rich text, a plain string, a select option, a user, a number,
 * or a list of any of those — and every shape must flatten to prompt-ready text.
 */
class JiraClientContextFieldsTest {
    private val mapper = ObjectMapper()

    private fun issue(fieldsJson: String) = mapper.readTree("""{"key":"ACME-38","fields":$fieldsJson}""")

    @Test
    fun `an ADF rich-text field flattens to its text`() {
        val node =
            issue(
                """{"customfield_10001":{"type":"doc","version":1,"content":[
                  {"type":"paragraph","content":[{"type":"text","text":"Use the bulk export API."}]},
                  {"type":"paragraph","content":[{"type":"text","text":"Batch size 500."}]}]}}""",
            )

        assertEquals(
            mapOf("customfield_10001" to "Use the bulk export API. Batch size 500."),
            JiraClient.parseContextFields(node, listOf("customfield_10001")),
        )
    }

    @Test
    fun `plain strings, numbers, options, users and arrays all flatten`() {
        val node =
            issue(
                """{
                  "customfield_1": "plain text",
                  "customfield_2": 42,
                  "customfield_3": {"value": "High"},
                  "customfield_4": {"displayName": "Bob QA"},
                  "customfield_5": [{"value": "Payments"}, {"value": "Reports"}]
                }""",
            )

        assertEquals(
            mapOf(
                "customfield_1" to "plain text",
                "customfield_2" to "42",
                "customfield_3" to "High",
                "customfield_4" to "Bob QA",
                "customfield_5" to "Payments, Reports",
            ),
            JiraClient.parseContextFields(node, listOf("customfield_1", "customfield_2", "customfield_3", "customfield_4", "customfield_5")),
        )
    }

    @Test
    fun `missing, null and blank fields are dropped rather than rendered empty`() {
        val node = issue("""{"customfield_1": null, "customfield_2": "  ", "customfield_3": {"type":"doc","content":[]}}""")

        assertEquals(
            emptyMap<String, String>(),
            JiraClient.parseContextFields(node, listOf("customfield_1", "customfield_2", "customfield_3", "customfield_404")),
        )
    }

    @Test
    fun `results follow the requested order and ids are matched past stray spaces`() {
        val node = issue("""{"customfield_1": "first", "customfield_2": "second"}""")

        assertEquals(
            listOf("customfield_2", "customfield_1"),
            JiraClient.parseContextFields(node, listOf(" customfield_2 ", "customfield_1")).keys.toList(),
        )
    }
}
