package com.synder.cruise.integration

import com.synder.cruise.delivery.docs.DocumentStorageHealth
import com.synder.cruise.integration.circleci.CircleCiClient
import com.synder.cruise.integration.cloudwatch.CloudWatchLogsReader
import com.synder.cruise.integration.confluence.ConfluenceClient
import com.synder.cruise.integration.dataapi.DataApiClient
import com.synder.cruise.integration.figma.FigmaClient
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.slack.SlackClient
import com.synder.cruise.integration.testserver.TestServerClient
import com.synder.cruise.sources.SourceSettings
import com.synder.cruise.tenancy.TenantContext
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import org.springframework.security.concurrent.DelegatingSecurityContextCallable
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component

/**
 * The one list of integrations the portal reports on.
 *
 * There were three: the manager health endpoint, its per-name variant, and the dashboard's own copy. Adding
 * Figma to two of them left it invisible in the third — which is the only one anybody looks at — and the
 * failure was indistinguishable from a token that does not work. A list that has to be edited in three
 * places gets edited in two.
 */
@Component
class IntegrationHealth(
    private val gitHubClient: GitHubClient,
    private val jiraClient: JiraClient,
    private val circleCiClient: CircleCiClient,
    private val slackClient: SlackClient,
    private val testServerClient: TestServerClient,
    private val figmaClient: FigmaClient,
    private val documentStorageHealth: DocumentStorageHealth,
    private val confluenceClient: ConfluenceClient,
    private val dataApiClient: DataApiClient,
    private val cloudWatch: CloudWatchLogsReader,
    private val sources: SourceSettings,
    private val availability: IntegrationAvailability,
) {
    /**
     * Name → how to ask whether it is working, in display order. Every integration the organization may use
     * ([IntegrationAvailability]), configured or not: this is what answers "test this connection", and an integration the
     * portal has plainly heard of must not come back as unknown just because nobody has filled its token in yet. One the
     * organization may not use is not tested at all ([unavailable] says which).
     */
    fun checks(): Map<String, () -> Boolean> = everyCheck().filterKeys { unavailable(it) == null }

    /** The integration connection test [name] is of, when the current organization may not use it; null otherwise. */
    fun unavailable(name: String): Integration? = Integration.ofConnectionTest(name)?.takeUnless(availability::isAvailable)

    private fun everyCheck(): Map<String, () -> Boolean> =
        linkedMapOf(
            // A connection's check throws why it failed, in a sentence for anybody ([ConnectionCheckFailed]).
            "github" to {
                gitHubClient.check()
                true
            },
            "jira" to {
                jiraClient.check()
                true
            },
            "circleci" to {
                circleCiClient.check()
                true
            },
            "slack" to {
                slackClient.check()
                true
            },
            "test-server" to {
                testServerClient.check()
                true
            },
            "figma" to {
                figmaClient.check()
                true
            },
            "files" to { documentStorageHealth.check() },
            // A source connector's check throws what went wrong: the reason the Sources tab shows.
            "confluence" to {
                confluenceClient.check()
                true
            },
            "data-api" to {
                dataApiClient.check()
                true
            },
            "cloudwatch" to {
                cloudWatch.check()
                true
            },
        )

    /** Name → UP or DOWN ([states]), for a caller that needs no reason. */
    fun statuses(): Map<String, String> = states(detailed = false).mapValues { (_, state) -> if (state.up) "UP" else "DOWN" }

    /**
     * Name → whether it works and why not, for the row on the dashboard. A check that throws is down: the caller asked
     * whether it works, and it does not. The reason is the check's own sentence when it has one for anybody
     * ([ConnectionCheckFailed]); what any other check threw — an address, a server's words — is a manager's to read, as in
     * Test connection, so it is given only with [detailed].
     *
     * Figma is left out until a token exists. Most projects have no designs to read, and a red dot
     * against an integration nobody set up reads as a fault rather than as an absence — the Settings
     * page is where you find out it is unconfigured, and it says so by testing it. A source connector
     * that is off is left out the same way.
     */
    fun states(detailed: Boolean): Map<String, ConnectionState> {
        val shown =
            checks()
                .filterKeys { it != "figma" || figmaClient.isConfigured() }
                .filterKeys { it != "confluence" || runCatching { sources.confluence() != null }.getOrDefault(false) }
                .filterKeys { it != "data-api" || runCatching { sources.dataApi() != null }.getOrDefault(false) }
                .filterKeys { it != "cloudwatch" || runCatching { sources.cloudwatch() != null }.getOrDefault(false) }
        // Each check waits for an outside service. Asked one after another, the slowest held up every other answer — and the
        // Dashboard with them; asked together, the answer takes as long as the slowest alone. Each runs as this thread does:
        // its tenant, whose settings it reads, and its caller.
        val tenant = TenantContext.snapshot()
        val caller = SecurityContextHolder.getContext()
        return Executors.newVirtualThreadPerTaskExecutor().use { pool ->
            shown
                .mapValues { (_, check) ->
                    pool.submit(DelegatingSecurityContextCallable(Callable { TenantContext.runAs(tenant) { stateOf(check, detailed) } }, caller))
                }.mapValues { (_, answer) -> answer.get() }
        }
    }

    /** What [check] says: up, or down with its own sentence — or, for a manager ([detailed]), what it threw. */
    private fun stateOf(
        check: () -> Boolean,
        detailed: Boolean,
    ): ConnectionState =
        try {
            ConnectionState(up = check())
        } catch (e: ConnectionCheckFailed) {
            ConnectionState(up = false, reason = e.message)
        } catch (e: Exception) {
            ConnectionState(up = false, reason = e.message?.take(MAX_REASON)?.takeIf { detailed })
        }

    private companion object {
        /** How much of what a check threw a manager is shown. */
        const val MAX_REASON = 300
    }
}
