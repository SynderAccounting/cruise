package com.synder.cruise.integration.jira.atlassian

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.service.SettingsLookup
import com.synder.cruise.settings.service.SettingsService
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.TestTenancy
import java.time.Instant
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/** Which Jira calls go through Atlassian (ACME-1473): the organization's connection, unless the project has a token of its own. */
class JiraAtlassianAccessTest {
    private val credentials = mock(CredentialResolver::class.java)
    private val lookup = mock(SettingsLookup::class.java)
    private val oauth = mock(JiraAtlassianOAuth::class.java)
    private val connections = JiraAtlassianConnections(credentials, lookup, mock(SettingsService::class.java), ObjectMapper())
    private val tokens = JiraAtlassianTokens(oauth, connections) { Instant.parse("2026-11-05T10:00:00Z") }
    private val access = JiraAtlassianAccess(connections, tokens, oauth, lookup)

    init {
        `when`(lookup.tenant()).thenReturn(TestTenancy.SEED)
        `when`(oauth.apiBase("cloud-1")).thenReturn("https://api.atlassian.com/ex/jira/cloud-1")
        `when`(oauth.refresh("r1")).thenReturn(AtlassianTokens("a1", null, 3600))
    }

    private fun connected() {
        val connection = JiraAtlassianConnection("cloud-1", "https://acme.atlassian.net", "Cruise bot", "r1", "boss@acme.example", Instant.EPOCH)
        `when`(credentials.resolveOrNull(IntegrationKeys.JIRA_OAUTH)).thenReturn(connections.write(connection))
    }

    private fun tokenRow(projectOwn: Boolean) =
        SettingsEntry(
            key = IntegrationKeys.JIRA_TOKEN,
            value = "token",
            category = SettingsCategory.INTEGRATION_TOKEN,
            orgId = SeedTenancy.ORG_ID,
            projectId = if (projectOwn) SeedTenancy.PROJECT_ID else null,
        )

    @Test
    fun `a connected organization's projects reach Jira through Atlassian, with the connection's token`() {
        connected()
        `when`(lookup.effective(IntegrationKeys.JIRA_TOKEN)).thenReturn(tokenRow(projectOwn = false))

        val route = access.route()!!

        assertThat(route.apiBase).isEqualTo("https://api.atlassian.com/ex/jira/cloud-1")
        assertThat(route.siteUrl).isEqualTo("https://acme.atlassian.net")
        assertThat(route.accessToken).isEqualTo("a1")
        assertThat(route.toString()).doesNotContain("a1")
        assertThat(access.site()).isEqualTo("https://acme.atlassian.net")
    }

    @Test
    fun `a project with a Jira token of its own keeps its own account`() {
        connected()
        `when`(lookup.effective(IntegrationKeys.JIRA_TOKEN)).thenReturn(tokenRow(projectOwn = true))

        assertThat(access.route()).isNull()
        assertThat(access.site()).isNull()
    }

    @Test
    fun `an organization without the connection reaches Jira with the token`() {
        assertThat(access.route()).isNull()
        assertThat(access.site()).isNull()
    }
}
