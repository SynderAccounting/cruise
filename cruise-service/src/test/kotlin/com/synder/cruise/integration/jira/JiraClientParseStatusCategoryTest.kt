package com.synder.cruise.integration.jira

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * A status name says nothing about whether the issue is closed — every workflow names its own — but the category Jira
 * files it under does. The sync reads it to tell a closed task whose issue is closed too.
 */
class JiraClientParseStatusCategoryTest {
    private val mapper = ObjectMapper()

    @Test
    fun `the category key comes from the status object`() {
        val fields = mapper.readTree("""{"status":{"name":"DEPLOY TO PROD","statusCategory":{"id":3,"key":"done","name":"Done"}}}""")

        assertThat(JiraClient.parseStatusCategory(fields)).isEqualTo("done")
    }

    @Test
    fun `a status without a category, or no status at all, parses to null`() {
        assertThat(JiraClient.parseStatusCategory(mapper.readTree("""{"status":{"name":"In Progress"}}"""))).isNull()
        assertThat(JiraClient.parseStatusCategory(mapper.readTree("""{"status":{"statusCategory":{"key":"  "}}}"""))).isNull()
        assertThat(JiraClient.parseStatusCategory(mapper.readTree("{}"))).isNull()
        assertThat(JiraClient.parseStatusCategory(null)).isNull()
    }
}
