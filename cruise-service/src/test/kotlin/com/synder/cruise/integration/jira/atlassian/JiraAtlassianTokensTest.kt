package com.synder.cruise.integration.jira.atlassian

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationException
import com.synder.cruise.settings.service.SettingsLookup
import com.synder.cruise.settings.service.SettingsService
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

/** Any value, for a parameter Kotlin holds non-null: the matcher's null is handed on as a generic value, which Kotlin does not check. */
private fun <T> anything(): T = ArgumentMatchers.any<T>()

class JiraAtlassianTokensTest {
    private val oauth = mock(JiraAtlassianOAuth::class.java)
    private val settings = mock(SettingsService::class.java)
    private val connections =
        JiraAtlassianConnections(mock(CredentialResolver::class.java), mock(SettingsLookup::class.java), settings, ObjectMapper())
    private var clock = Instant.parse("2026-11-05T10:00:00Z")
    private val tokens = JiraAtlassianTokens(oauth, connections) { clock }
    private val orgId = UUID.randomUUID()

    /** The organization's row as the database holds it: none once removed. */
    private var stored: String? = connections.write(connection("r1"))

    init {
        // The conditional save writes only while the row still holds what it is asked to.
        doAnswer {
            @Suppress("UNCHECKED_CAST")
            val holds = it.arguments[2] as (String) -> Boolean
            val row = stored
            (row != null && holds(row)).also { written -> if (written) stored = it.arguments[1] as String }
        }.`when`(settings).replacePortalKey(anyString(), anyString(), anything())
    }

    private fun connection(refreshToken: String) =
        JiraAtlassianConnection("cloud-1", "https://acme.atlassian.net", "Cruise bot", refreshToken, "boss@acme.example", Instant.EPOCH)

    private fun storedToken(): String? = stored?.let { connections.parse(it)?.refreshToken }

    @Test
    fun `an access token is held until a minute before its end, then refreshed`() {
        `when`(oauth.refresh("r1")).thenReturn(AtlassianTokens("a1", null, 3600))

        assertThat(tokens.accessToken(orgId, connection("r1"))).isEqualTo("a1")
        clock = clock.plusSeconds(3500)
        assertThat(tokens.accessToken(orgId, connection("r1"))).isEqualTo("a1")
        verify(oauth, times(1)).refresh("r1")

        `when`(oauth.refresh("r1")).thenReturn(AtlassianTokens("a2", null, 3600))
        clock = clock.plusSeconds(60)
        assertThat(tokens.accessToken(orgId, connection("r1"))).isEqualTo("a2")
        verify(oauth, times(2)).refresh("r1")
    }

    @Test
    fun `a rotated refresh token is saved at once, and a stale read of the old one spends the newest`() {
        `when`(oauth.refresh("r1")).thenReturn(AtlassianTokens("a1", "r2", 3600))

        assertThat(tokens.accessToken(orgId, connection("r1"))).isEqualTo("a1")
        assertThat(storedToken()).isEqualTo("r2")

        // The old token read again — a transaction that still sees the row as it was — is taken as the same connection.
        assertThat(tokens.accessToken(orgId, connection("r1"))).isEqualTo("a1")
        clock = clock.plusSeconds(3600)
        `when`(oauth.refresh("r2")).thenReturn(AtlassianTokens("a2", "r3", 3600))
        assertThat(tokens.accessToken(orgId, connection("r1"))).isEqualTo("a2")
        assertThat(storedToken()).isEqualTo("r3")
        verify(oauth, times(1)).refresh("r1")
    }

    @Test
    fun `the exchange's tokens are kept, so the first calls need no refresh`() {
        tokens.keep(orgId, AtlassianTokens("a0", "r1", 3600), "r1")

        assertThat(tokens.accessToken(orgId, connection("r1"))).isEqualTo("a0")
        verify(oauth, never()).refresh("r1")
    }

    @Test
    fun `a refresh token Atlassian refused fails every later call at once, without retries, until a new connection`() {
        `when`(oauth.refresh("r1")).thenThrow(AtlassianRefused("invalid_grant", "Unknown or invalid refresh token.", 403))

        repeat(3) {
            assertThatThrownBy { tokens.accessToken(orgId, connection("r1")) }
                .isInstanceOfSatisfying(IntegrationException::class.java) { assertThat(it.cause).isNull() }
                .hasMessageContaining("invalid_grant")
                .hasMessageContaining("Organization settings → Connections → Jira")
        }
        verify(oauth, times(1)).refresh("r1")

        tokens.keep(orgId, AtlassianTokens("b0", "new", 3600), "new")
        assertThat(tokens.accessToken(orgId, connection("new"))).isEqualTo("b0")
    }

    @Test
    fun `a caller still holding a connection replaced or removed since is refused, and spends nothing`() {
        `when`(oauth.refresh("r1")).thenReturn(AtlassianTokens("a1", null, 3600))
        tokens.accessToken(orgId, connection("r1"))
        tokens.keep(orgId, AtlassianTokens("b0", "new", 3600), "new")
        clock = clock.plusSeconds(3600)

        assertThatThrownBy { tokens.accessToken(orgId, connection("r1")) }.hasMessageContaining("changed while this ran")
        verify(oauth, times(1)).refresh("r1")

        tokens.forget(orgId)
        assertThatThrownBy { tokens.accessToken(orgId, connection("new")) }.hasMessageContaining("changed while this ran")
        verify(oauth, never()).refresh("new")
    }

    @Test
    fun `a rotation never brings back a connection removed meanwhile`() {
        `when`(oauth.refresh("r1")).thenReturn(AtlassianTokens("a1", "r2", 3600))
        stored = null

        assertThatThrownBy { tokens.accessToken(orgId, connection("r1")) }.hasMessageContaining("changed while this ran")
        assertThat(stored).isNull()
    }

    @Test
    fun `a rotated token that could not be saved is still used until the portal restarts`() {
        `when`(oauth.refresh("r1")).thenReturn(AtlassianTokens("a1", "r2", 3600))
        doThrow(IllegalStateException("database down")).`when`(settings).replacePortalKey(anyString(), anyString(), anything())

        assertThat(tokens.accessToken(orgId, connection("r1"))).isEqualTo("a1")
        clock = clock.plusSeconds(3600)
        `when`(oauth.refresh("r2")).thenReturn(AtlassianTokens("a2", "r3", 3600))
        assertThat(tokens.accessToken(orgId, connection("r1"))).isEqualTo("a2")
    }
}
