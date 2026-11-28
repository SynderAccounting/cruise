package com.synder.cruise.integration.jira

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.noAtlassian
import com.synder.cruise.integration.unguardedHttp
import com.synder.cruise.sources.ExampleSources
import com.synder.cruise.sources.SourceSettingKeys
import com.synder.cruise.sources.canonicalSourceSettings
import com.synder.cruise.sources.sourceSettingsOf
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito

/**
 * The fields an issue is read with: Jira's own, and the custom field behind each role `sources.jira` names — none for a role
 * whose id is empty, as a new organization's Jira starts, since Jira refuses an empty field name.
 */
class JiraClientIssueFieldsTest {
    private val mapper = ObjectMapper()

    private fun client(jira: String) =
        JiraClient(
            Mockito.mock(CredentialResolver::class.java),
            mapper,
            unguardedHttp(),
            sourceSettingsOf(ExampleSources.values + (SourceSettingKeys.JIRA to jira)),
            noAtlassian(),
        )

    @Test
    fun `every role's custom field is read with an issue`() {
        val fields =
            JiraClient(
                Mockito.mock(CredentialResolver::class.java),
                mapper,
                unguardedHttp(),
                canonicalSourceSettings(),
                noAtlassian(),
            ).issueFields()

        assertThat(fields.split(",")).contains("summary", "customfield_10001", "customfield_10006", "reporter").hasSize(19)
    }

    @Test
    fun `a role whose field id is empty is not asked for`() {
        val jira = mapper.readTree(ExampleSources.values.getValue(SourceSettingKeys.JIRA)) as ObjectNode
        val fields = jira["fields"] as ObjectNode
        fields
            .fieldNames()
            .asSequence()
            .toList()
            .forEach { fields.put(it, "") }
        fields.put("testServer", "customfield_10006")

        assertThat(client(jira.toString()).issueFields()).isEqualTo(
            "summary,status,issuetype,assignee,fixVersions,subtasks,parent,timespent,aggregatetimespent,customfield_10006,description,labels,reporter",
        )
    }
}
