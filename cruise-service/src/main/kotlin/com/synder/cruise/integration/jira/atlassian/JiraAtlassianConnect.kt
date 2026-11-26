package com.synder.cruise.integration.jira.atlassian

import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.security.OneTimeStore
import com.synder.cruise.settings.domain.SettingLevel
import com.synder.cruise.settings.dto.SettingEntryRequest
import com.synder.cruise.settings.service.SettingWrites
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.net.URI
import java.time.Duration
import java.time.Instant
import java.util.UUID
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component

/**
 * Connect with Atlassian, for a MANAGER of the organization the request runs in — the controller checks the role:
 * - [start] keeps who asked behind a value the authorization request carries as its `state` (`jira-connect.<value>`) and a
 *   nonce for the browser's cookie;
 * - Atlassian sends the browser back to the sign-in's callback, which hands the code to the settings page
 *   ([com.synder.cruise.security.JiraConnectCallbackFilter]);
 * - the page posts it to [complete], by the same manager in the same organization and browser: the code is exchanged, the
 *   Jira site chosen, the account read, and the connection saved. JIRA_URL is filled with the site when it was empty — never
 *   changed: an account that does not reach the site set is refused instead.
 */
@Component
class JiraAtlassianConnect(
    private val oauth: JiraAtlassianOAuth,
    private val connections: JiraAtlassianConnections,
    private val tokens: JiraAtlassianTokens,
    private val credentials: CredentialResolver,
    private val settingWrites: SettingWrites,
    private val now: () -> Instant,
) {
    /** The one Spring uses: the system clock. */
    @Autowired
    constructor(
        oauth: JiraAtlassianOAuth,
        connections: JiraAtlassianConnections,
        tokens: JiraAtlassianTokens,
        credentials: CredentialResolver,
        settingWrites: SettingWrites,
    ) : this(oauth, connections, tokens, credentials, settingWrites, Instant::now)

    private val intents = OneTimeStore<JiraConnectIntent>(TTL, now)

    fun status(orgId: UUID): JiraAtlassianStatus =
        asOrganization(orgId) {
            val connection = connections.stored()
            JiraAtlassianStatus(
                available = oauth.available,
                connected = connection != null,
                siteUrl = connection?.siteUrl,
                account = connection?.account,
                connectedBy = connection?.connectedBy,
                connectedAt = connection?.connectedAt,
            )
        }

    fun start(
        orgId: UUID,
        email: String,
    ): JiraConnectStart {
        check(oauth.available) { "Connect with Atlassian is not set up on this server: its Atlassian app is missing" }
        val issued = intents.issue(JiraConnectIntent(orgId, email))
        return JiraConnectStart(oauth.authorizeUrl(STATE_PREFIX + issued.value), issued.nonce)
    }

    /**
     * The organization a connection's [state] was started for, while it is open; null for any other state. Only says where
     * Atlassian's return goes ([com.synder.cruise.security.JiraConnectCallbackFilter]): [complete] spends it, by the nonce.
     */
    fun organizationOf(state: String): UUID? = intents.peek(state.removePrefix(STATE_PREFIX))?.orgId

    /** Completes the connection [state] started with Atlassian's [code]; [nonce] is the browser's cookie. */
    fun complete(
        orgId: UUID,
        email: String,
        state: String,
        code: String,
        nonce: String?,
    ): JiraAtlassianStatus {
        val intent =
            intents.redeem(state.removePrefix(STATE_PREFIX), nonce)
                ?: throw IllegalArgumentException("This Connect with Atlassian has expired, or was started in another browser: start it again")
        // Refused as a bad request, not 403: the page would take a 403 for an expired session and send it again.
        require(intent.orgId == orgId && intent.email.equals(email, ignoreCase = true)) {
            "This Connect with Atlassian was started by another person or in another organization: start it again"
        }
        val granted = refusedAsBadRequest { oauth.exchange(code) }
        val refreshToken =
            granted.refreshToken
                ?: throw IllegalStateException("Atlassian sent no refresh token: the app must ask for the offline_access scope")
        // Confluence's sites come in the same list: a Jira site is one granted the scopes the connection asked for.
        val sites = refusedAsBadRequest { oauth.sites(granted.accessToken) }.filter { site -> site.scopes.any { it in oauth.scopes } }
        val account = refusedAsBadRequest { oauth.account(granted.accessToken) }
        return asOrganization(orgId) {
            val jiraUrl = credentials.resolveOrNull(IntegrationKeys.JIRA_URL)?.trim()?.trimEnd('/')
            val site = siteOf(sites, jiraUrl)
            tokens.exclusive(orgId) {
                connections.save(
                    JiraAtlassianConnection(
                        cloudId = site.cloudId,
                        siteUrl = site.url,
                        account = listOfNotNull(account.name, account.email?.let { "<$it>" }).joinToString(" ").ifBlank { account.accountId },
                        refreshToken = refreshToken,
                        connectedBy = intent.email,
                        connectedAt = now(),
                    ),
                )
                tokens.keep(orgId, granted, refreshToken)
            }
            if (jiraUrl.isNullOrEmpty()) settingWrites.set(IntegrationKeys.JIRA_URL, SettingLevel.ORG, SettingEntryRequest(value = site.url))
            status(orgId)
        }
    }

    /** Removes the organization's connection: its Jira is reached with the API token again, when one is set. */
    fun disconnect(orgId: UUID): Boolean =
        asOrganization(orgId) {
            tokens.exclusive(orgId) { connections.remove().also { tokens.forget(orgId) } }
        }

    /**
     * The Jira site of [sites] the connection is for: the one [jiraUrl] names when it is set — an account that does not reach
     * it is refused, the address is not changed — else the only one; several are refused, naming them.
     */
    internal fun siteOf(
        sites: List<AtlassianSite>,
        jiraUrl: String?,
    ): AtlassianSite {
        require(sites.isNotEmpty()) { "The Atlassian account reaches no Jira site: grant Cruise access to the site on Atlassian's page" }
        val names = sites.joinToString { it.url }
        if (!jiraUrl.isNullOrEmpty()) {
            val host = hostOf(jiraUrl)
            return sites.firstOrNull { hostOf(it.url) == host }
                ?: throw IllegalArgumentException(
                    "The Atlassian account reaches $names, not the Jira URL set ($jiraUrl): connect with an account of that site, " +
                        "or change the Jira URL first",
                )
        }
        return sites.singleOrNull()
            ?: throw IllegalArgumentException("The Atlassian account reaches several Jira sites ($names): set the Jira URL to one of them first")
    }

    private fun hostOf(url: String): String? = runCatching { URI.create(url).host?.lowercase() }.getOrNull()

    private fun <T> refusedAsBadRequest(call: () -> T): T =
        try {
            call()
        } catch (e: AtlassianRefused) {
            throw IllegalArgumentException(e.message, e)
        }

    /** Runs [block] as the organization itself: its own settings, whatever project the request has open. */
    private fun <T> asOrganization(
        orgId: UUID,
        block: () -> T,
    ): T = TenantContext.run(Tenant(orgId, null), block)

    companion object {
        /** How long a started connection waits for the person to come back from Atlassian's page. */
        val TTL: Duration = Duration.ofMinutes(10)

        /** What a connection's `state` starts with: how its return is told from a sign-in's on the shared callback. */
        const val STATE_PREFIX = "jira-connect."

        /** The cookie that keeps a started connection's nonce, sent back to the completion alone. */
        const val NONCE_COOKIE = "cruise_jira_connect"
    }
}
