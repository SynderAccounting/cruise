package com.synder.cruise.delivery.github.webhook

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.delivery.github.webhook.domain.GitHubAppInstallation
import com.synder.cruise.delivery.github.webhook.repository.GitHubAppInstallationRepository
import com.synder.cruise.delivery.github.webhook.service.GitHubWebhooksService
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.security.OneTimeStore
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.tenancy.Tenancy
import com.synder.cruise.tenancy.TenantContext
import java.time.Duration
import java.time.Instant
import java.util.UUID
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Connect the GitHub App, for a MANAGER of the organization the request runs in — the controller checks the role.
 * GitHub sends one webhook for every installation of the app, so the portal must know whose each installation is before
 * it lets a delivery set an organization's projects going ([GitHubWebhooksService]). A manager proves it with their GitHub account:
 * - [start] keeps who asked behind a value the authorization request carries as its `state` (`github-app.<value>`) and a
 *   nonce for the browser's cookie;
 * - GitHub sends the browser back to the sign-in's callback, which hands the code to the settings page
 *   ([com.synder.cruise.security.GitHubAppCallbackFilter]);
 * - the page posts it to [complete], by the same manager in the same organization and browser: the code is exchanged for a
 *   user token, and each installation of the app that token reaches is connected to the organization when it is installed
 *   on the GitHub organization of one of the organization's projects and connected to no other organization. An
 *   installation the person's GitHub account cannot reach can never be connected, so nobody routes another company's
 *   deliveries to themselves.
 */
@Component
class GitHubAppConnect(
    private val oauth: GitHubAppOAuth,
    private val installations: GitHubAppInstallationRepository,
    private val gitHubWebhooksService: GitHubWebhooksService,
    private val credentials: CredentialResolver,
    private val tenancy: Tenancy,
    private val settings: DeliverySettingsResolver,
    private val now: () -> Instant,
) {
    /** The one Spring uses: the system clock. */
    @Autowired
    constructor(
        oauth: GitHubAppOAuth,
        installations: GitHubAppInstallationRepository,
        gitHubWebhooksService: GitHubWebhooksService,
        credentials: CredentialResolver,
        tenancy: Tenancy,
        settings: DeliverySettingsResolver,
    ) : this(oauth, installations, gitHubWebhooksService, credentials, tenancy, settings, Instant::now)

    private val intents = OneTimeStore<GitHubAppConnectIntent>(TTL, now)

    fun status(orgId: UUID): GitHubAppStatus =
        GitHubAppStatus(
            available = oauth.available && gitHubWebhooksService.configured(),
            installUrl = credentials.resolveOrNull(PlatformSettingKeys.GITHUB_APP_INSTALL_URL)?.trim()?.takeIf { it.startsWith("https://") },
            installations =
                installations.findByOrgIdOrderByConnectedAtAsc(orgId).map {
                    GitHubAppInstallationView(it.installationId, it.accountLogin, it.accountType, it.connectedBy, it.connectedAt)
                },
        )

    fun start(
        orgId: UUID,
        email: String,
    ): GitHubAppConnectStart {
        check(oauth.available && gitHubWebhooksService.configured()) { "The GitHub App is not set up on this server" }
        val issued = intents.issue(GitHubAppConnectIntent(orgId, email))
        return GitHubAppConnectStart(oauth.authorizeUrl(STATE_PREFIX + issued.value), issued.nonce)
    }

    /**
     * The organization a connection's [state] was started for, while it is open; null for any other state. Only says where
     * GitHub's return goes ([com.synder.cruise.security.GitHubAppCallbackFilter]): [complete] spends it, by the nonce.
     */
    fun organizationOf(state: String): UUID? = intents.peek(state.removePrefix(STATE_PREFIX))?.orgId

    /** Completes the connection [state] started with GitHub's [code]; [nonce] is the browser's cookie. */
    fun complete(
        orgId: UUID,
        email: String,
        state: String,
        code: String,
        nonce: String?,
    ): GitHubAppConnected {
        val intent =
            intents.redeem(state.removePrefix(STATE_PREFIX), nonce)
                ?: throw IllegalArgumentException("This Connect the GitHub App has expired, or was started in another browser: start it again")
        // Refused as a bad request, not 403: the page would take a 403 for an expired session and send it again.
        require(intent.orgId == orgId && intent.email.equals(email, ignoreCase = true)) {
            "This Connect the GitHub App was started by another person or in another organization: start it again"
        }
        val reachable =
            refusedAsBadRequest {
                val token = oauth.exchange(code)
                oauth.installations(token)
            }
        val owners = projectOwners(orgId)
        val (matching, skipped) = reachable.partition { it.login.lowercase() in owners }
        val connected = mutableListOf<String>()
        val elsewhere = mutableListOf<String>()
        matching.forEach { found ->
            val existing = installations.findByInstallationId(found.installationId)
            when {
                existing == null ->
                    try {
                        installations.save(
                            GitHubAppInstallation(
                                installationId = found.installationId,
                                orgId = orgId,
                                accountLogin = found.login.take(MAX_LOGIN),
                                accountType = found.type?.take(MAX_TYPE),
                                connectedBy = intent.email,
                                connectedAt = now(),
                            ),
                        )
                        connected += found.login
                    } catch (e: DataIntegrityViolationException) {
                        // Another organization connected it a moment ago.
                        elsewhere += found.login
                    }
                existing.orgId == orgId -> {
                    existing.accountLogin = found.login.take(MAX_LOGIN)
                    existing.accountType = found.type?.take(MAX_TYPE)
                    installations.save(existing)
                    connected += found.login
                }
                else -> elsewhere += found.login
            }
        }
        logger.info {
            "GitHub App connected to organization $orgId by ${intent.email}: ${connected.ifEmpty { listOf("none") }.joinToString()}" +
                (if (elsewhere.isEmpty()) "" else "; connected elsewhere: ${elsewhere.joinToString()}")
        }
        return GitHubAppConnected(status(orgId), connected, elsewhere, skipped.map { it.login })
    }

    /** Disconnects one of the organization's installations: its deliveries go nowhere until it is connected again. */
    fun disconnect(
        orgId: UUID,
        installationId: Long,
    ): Boolean = installations.deleteByOrgIdAndInstallationId(orgId, installationId) > 0

    /** The GitHub organizations the organization's live projects take their work from, lower case. */
    private fun projectOwners(orgId: UUID): Set<String> =
        tenancy
            .liveProjects()
            .filter { it.orgId == orgId }
            .mapNotNull { tenant -> TenantContext.run(tenant) { GitHubOrgName.of(settings) } }
            .map { it.lowercase() }
            .toSet()

    private fun <T> refusedAsBadRequest(call: () -> T): T =
        try {
            call()
        } catch (e: GitHubRefused) {
            throw IllegalArgumentException(e.message, e)
        }

    companion object {
        /** How long a started connection waits for the person to come back from GitHub's page. */
        val TTL: Duration = Duration.ofMinutes(10)

        /** What a connection's `state` starts with: how its return is told from a sign-in's on the shared callback. */
        const val STATE_PREFIX = "github-app."

        /** The cookie that keeps a started connection's nonce, sent back to the completion alone. */
        const val NONCE_COOKIE = "cruise_github_app_connect"

        private const val MAX_LOGIN = 100
        private const val MAX_TYPE = 20
    }
}
