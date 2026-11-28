package com.synder.cruise.integration.jira

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The settings inspector reads ONE ISSUE with `?expand=names`, not a project's create screen. That is
 * the whole reason it changed: fields filled in after creation — the "Technical details" tab and its
 * neighbours, which is what anyone is actually hunting for — never appear in create-meta.
 */
class JiraClientParseIssueFieldsTest {
    private val mapper = ObjectMapper()

    private fun read(json: String) = JiraClient.parseIssueFields(mapper.readTree(json))

    @Test
    fun `every named field comes back with its id, label and flattened value`() {
        val parsed =
            read(
                """{
                  "key": "ACME-38",
                  "names": { "summary": "Summary", "customfield_10001": "Technical details" },
                  "fields": {
                    "summary": "Amazon refunds",
                    "customfield_10001": {"type":"doc","content":[
                      {"type":"paragraph","content":[{"type":"text","text":"Use the bulk export API."}]}]}
                  }
                }""",
            )

        assertThat(parsed.key).isEqualTo("ACME-38")
        assertThat(parsed.summary).isEqualTo("Amazon refunds")
        val technical = parsed.fields.single { it.id == "customfield_10001" }
        assertThat(technical.name).isEqualTo("Technical details")
        assertThat(technical.custom).isTrue()
        assertThat(technical.hasValue).isTrue()
        assertThat(technical.preview).isEqualTo("Use the bulk export API.")
    }

    /** An empty field still has the id somebody came here to copy, so it must not be dropped. */
    @Test
    fun `a field the issue has but never filled in is listed, marked empty`() {
        val parsed =
            read("""{"key":"ACME-1","names":{"customfield_1":"Score"},"fields":{"customfield_1":null}}""")

        val field = parsed.fields.single()
        assertThat(field.name).isEqualTo("Score")
        assertThat(field.hasValue).isFalse()
        assertThat(field.preview).isNull()
    }

    @Test
    fun `fields are sorted by label, case-insensitively`() {
        val parsed =
            read(
                """{"key":"ACME-1","names":{"a":"zebra","b":"Apple","c":"mango"},
                    "fields":{"a":"1","b":"2","c":"3"}}""",
            )

        assertThat(parsed.fields.map { it.name }).containsExactly("Apple", "mango", "zebra")
    }

    @Test
    fun `a long value is truncated so the table stays readable`() {
        val parsed =
            read("""{"key":"ACME-1","names":{"customfield_1":"Notes"},"fields":{"customfield_1":"${"x".repeat(400)}"}}""")

        assertThat(parsed.fields.single().preview).hasSize(301).endsWith("…")
    }

    @Test
    fun `a response without names yields nothing rather than throwing`() {
        assertThat(JiraClient.parseIssueFields(null).fields).isEmpty()
        assertThat(read("""{"key":"ACME-1"}""").fields).isEmpty()
    }
}
