package com.synder.cruise.integration.jira.atlassian

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.settings.domain.SettingLevel
import com.synder.cruise.settings.dto.SettingEntryRequest
import com.synder.cruise.settings.service.SettingWrites
import com.synder.cruise.settings.service.SettingsLookup
import com.synder.cruise.settings.service.SettingsService
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`

class JiraAtlassianConnectTest {
    private val oauth = mock(JiraAtlassianOAuth::class.java)
    private val credentials = mock(CredentialResolver::class.java)
    private val settings = mock(SettingsService::class.java)
    private val settingWrites = mock(SettingWrites::class.java)
    private val connections = JiraAtlassianConnections(credentials, mock(SettingsLookup::class.java), settings, ObjectMapper())
    private val clock = Instant.parse("2026-11-05T10:00:00Z")
    private val connect =
        JiraAtlassianConnect(oauth, connections, JiraAtlassianTokens(oauth, connections) { clock }, credentials, settingWrites) { clock }
    private val orgId = UUID.randomUUID()

    /** The connection's row as last saved. */
    private var saved: String? = null

    private val acme = AtlassianSite("cloud-1", "https://acme.atlassian.net", "acme", listOf("read:jira-work", "write:jira-work"))
    private val other = AtlassianSite("cloud-2", "https://other.atlassian.net", "other", listOf("read:jira-work"))
    private val wiki = AtlassianSite("cloud-3", "https://acme.atlassian.net", "acme", listOf("read:confluence-content.all"))

    init {
        `when`(oauth.available).thenReturn(true)
        `when`(oauth.scopes).thenReturn(setOf("read:jira-work", "write:jira-work", "read:jira-user", "offline_access", "read:me"))
        `when`(oauth.authorizeUrl(anyString())).thenAnswer { "https://auth.atlassian.com/authorize?state=${it.arguments[0]}" }
        doAnswer { saved = it.arguments[1] as String }.`when`(settings).putPortalKey(anyString(), anyString())
    }

    private fun answered(vararg sites: AtlassianSite) {
        `when`(oauth.exchange("code-1")).thenReturn(AtlassianTokens("access-1", "refresh-1", 3600))
        `when`(oauth.sites("access-1")).thenReturn(sites.toList())
        `when`(oauth.account("access-1")).thenReturn(AtlassianAccount("acc-1", "Cruise bot", "bot@acme.example"))
    }

    @Test
    fun `a started connection completes in the same browser, saved with the site, the account and the refresh token`() {
        answered(acme, other, wiki)
        `when`(credentials.resolveOrNull(IntegrationKeys.JIRA_URL)).thenReturn("https://acme.atlassian.net/")
        val started = connect.start(orgId, "boss@acme.example")
        val state = started.authorizeUrl.substringAfter("state=")
        assertThat(state).startsWith(JiraAtlassianConnect.STATE_PREFIX)
        `when`(credentials.resolveOrNull(IntegrationKeys.JIRA_OAUTH)).thenAnswer { saved }

        val status = connect.complete(orgId, "Boss@acme.example", state, "code-1", started.nonce)

        val connection = connections.parse(saved!!)!!
        assertThat(connection.cloudId).isEqualTo("cloud-1")
        assertThat(connection.siteUrl).isEqualTo("https://acme.atlassian.net")
        assertThat(connection.account).isEqualTo("Cruise bot <bot@acme.example>")
        assertThat(connection.refreshToken).isEqualTo("refresh-1")
        assertThat(connection.connectedBy).isEqualTo("boss@acme.example")
        assertThat(connection.connectedAt).isEqualTo(clock)
        assertThat(status.connected).isTrue()
        assertThat(status.siteUrl).isEqualTo("https://acme.atlassian.net")
        // The Jira URL already names the site: it is left as it is.
        verifyNoInteractions(settingWrites)
    }

    @Test
    fun `an empty Jira URL is filled with the only site the account reaches`() {
        answered(acme, wiki)
        val started = connect.start(orgId, "boss@acme.example")

        connect.complete(orgId, "boss@acme.example", started.authorizeUrl.substringAfter("state="), "code-1", started.nonce)

        verify(settingWrites).set(IntegrationKeys.JIRA_URL, SettingLevel.ORG, SettingEntryRequest(value = "https://acme.atlassian.net"))
    }

    @Test
    fun `a code brought to another browser, or by another person, completes nothing`() {
        answered(acme)
        val started = connect.start(orgId, "boss@acme.example")
        val state = started.authorizeUrl.substringAfter("state=")

        assertThatThrownBy { connect.complete(orgId, "boss@acme.example", state, "code-1", "another-browser") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("start it again")

        val again = connect.start(orgId, "boss@acme.example")
        assertThatThrownBy { connect.complete(orgId, "someone@acme.example", again.authorizeUrl.substringAfter("state="), "code-1", again.nonce) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("started by another person")
        verify(oauth, never()).exchange("code-1")
    }

    @Test
    fun `the site is the one the Jira URL names, else the only one`() {
        assertThat(connect.siteOf(listOf(other, acme), "https://ACME.atlassian.net")).isEqualTo(acme)
        assertThat(connect.siteOf(listOf(acme), null)).isEqualTo(acme)
        assertThatThrownBy { connect.siteOf(listOf(other), "https://acme.atlassian.net") }
            .hasMessageContaining("not the Jira URL set (https://acme.atlassian.net)")
        assertThatThrownBy { connect.siteOf(listOf(acme, other), null) }
            .hasMessageContaining("several Jira sites (https://acme.atlassian.net, https://other.atlassian.net)")
        assertThatThrownBy { connect.siteOf(emptyList(), null) }.hasMessageContaining("reaches no Jira site")
    }

    @Test
    fun `Atlassian's refusal of the code is the request's fault`() {
        `when`(oauth.exchange("stale")).thenThrow(AtlassianRefused("invalid_grant", "Invalid authorization code", 403))
        val started = connect.start(orgId, "boss@acme.example")

        assertThatThrownBy { connect.complete(orgId, "boss@acme.example", started.authorizeUrl.substringAfter("state="), "stale", started.nonce) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("invalid_grant")
    }

    @Test
    fun `disconnect removes the organization's connection`() {
        `when`(settings.removePortalKey(IntegrationKeys.JIRA_OAUTH)).thenReturn(true)

        assertThat(connect.disconnect(orgId)).isTrue()
    }
}
