package com.synder.cruise.integration.jira

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The read side had no labels at all — only `addLabel` — so nothing in the portal could tell whether an issue
 * carries the label that lets a developer start QA on it.
 */
class JiraClientParseLabelsTest {
    private val mapper = ObjectMapper()

    @Test
    fun `labels come back in the order Jira lists them`() {
        val fields = mapper.readTree("""{"labels":["dev.testing","AI","backend"]}""")

        assertThat(JiraClient.parseLabels(fields)).containsExactly("dev.testing", "AI", "backend")
    }

    @Test
    fun `an issue with no labels parses to an empty list, not a failure`() {
        assertThat(JiraClient.parseLabels(mapper.readTree("""{"labels":[]}"""))).isEmpty()
        assertThat(JiraClient.parseLabels(mapper.readTree("{}"))).isEmpty()
        assertThat(JiraClient.parseLabels(null)).isEmpty()
    }

    @Test
    fun `blanks are dropped so they cannot match an empty configured label`() {
        val fields = mapper.readTree("""{"labels":["  ","QA"]}""")

        assertThat(JiraClient.parseLabels(fields)).containsExactly("QA")
    }

    @Test
    fun `the instance label list is parsed from its values page`() {
        val page = mapper.readTree("""{"maxResults":1000,"values":["AI","dev.testing","  ","backend"]}""")

        assertThat(JiraClient.parseLabelValues(page)).containsExactly("AI", "dev.testing", "backend")
    }

    @Test
    fun `a label page with no values is empty, not an error`() {
        assertThat(JiraClient.parseLabelValues(mapper.readTree("{}"))).isEmpty()
        assertThat(JiraClient.parseLabelValues(null)).isEmpty()
    }
}
