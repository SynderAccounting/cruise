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
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.mockito.stubbing.Answer

/**
 * The Dashboard's row of integrations says why one is down: a check's own sentence to everybody, what any other check
 * threw to a manager alone — it may name an address, as Test connection does for the same person.
 */
class IntegrationHealthStatesTest {
    private val gitHub = mock(GitHubClient::class.java)
    private val jira = mock(JiraClient::class.java)
    private val circleCi = mock(CircleCiClient::class.java)

    private val health =
        IntegrationHealth(
            gitHub,
            jira,
            circleCi,
            mock(SlackClient::class.java),
            mock(TestServerClient::class.java),
            mock(FigmaClient::class.java),
            mock(DocumentStorageHealth::class.java),
            mock(ConfluenceClient::class.java),
            mock(DataApiClient::class.java),
            mock(CloudWatchLogsReader::class.java),
            mock(SourceSettings::class.java),
            // Every integration available to the organization.
            mock(IntegrationAvailability::class.java) { call -> if (call.method.returnType == Boolean::class.javaPrimitiveType) true else null },
        )

    @Test
    fun `GitHub's own sentence is everybody's to read, another check's words a manager's`() {
        `when`(gitHub.check()).thenThrow(ConnectionCheckFailed("GitHub refused the token (401: Bad credentials)"))
        `when`(jira.check()).thenThrow(IllegalStateException("I/O error on GET request for \"https://jira.internal.example\""))

        val member = health.states(detailed = false)
        val manager = health.states(detailed = true)

        assertThat(member["github"]).isEqualTo(ConnectionState(up = false, reason = "GitHub refused the token (401: Bad credentials)"))
        assertThat(member["jira"]).describedAs("an address is not a member's to read").isEqualTo(ConnectionState(up = false, reason = null))
        assertThat(manager["jira"]?.reason).contains("jira.internal.example")
        assertThat(member["circleci"]).isEqualTo(ConnectionState(up = true))
        assertThat(health.statuses()).containsEntry("github", "DOWN").containsEntry("jira", "DOWN").containsEntry("circleci", "UP")
    }

    /** The document storage's check still answers yes or no: the mock's no is down, with nothing to read. */
    @Test
    fun `a check that answers no without a word is down with no reason`() {
        assertThat(health.states(detailed = true)["files"]).isEqualTo(ConnectionState(up = false, reason = null))
    }

    @Test
    fun `a connection whose check says why is down with that sentence for everybody`() {
        `when`(circleCi.check()).thenThrow(ConnectionCheckFailed("CircleCI refused the credentials (401)"))

        assertThat(
            health.states(detailed = false)["circleci"],
        ).isEqualTo(ConnectionState(up = false, reason = "CircleCI refused the credentials (401)"))
    }

    /** Asked together, the checks take as long as the slowest alone — each as the tenant that asked, whose settings it reads. */
    @Test
    fun `the checks run together, each as the tenant that asked`() {
        val seen = ConcurrentHashMap<String, Tenant?>()

        fun slow(name: String) =
            Answer<Unit> {
                seen[name] = TenantContext.get()
                Thread.sleep(SLOW_CHECK_MS)
            }
        `when`(gitHub.check()).thenAnswer(slow("github"))
        `when`(jira.check()).thenAnswer(slow("jira"))
        `when`(circleCi.check()).thenAnswer(slow("circleci"))
        val tenant = Tenant(UUID.randomUUID(), UUID.randomUUID())

        val started = System.nanoTime()
        val states = TenantContext.run(tenant) { health.states(detailed = false) }
        val took = Duration.ofNanos(System.nanoTime() - started)

        assertThat(states.keys.toList()).describedAs("in display order").startsWith("github", "jira", "circleci")
        assertThat(states["jira"]).isEqualTo(ConnectionState(up = true))
        assertThat(seen).containsOnlyKeys("github", "jira", "circleci")
        assertThat(seen.values).containsOnly(tenant)
        assertThat(took).describedAs("three checks of %d ms each", SLOW_CHECK_MS).isLessThan(Duration.ofMillis(SLOW_CHECK_MS * 5 / 2))
    }

    private companion object {
        const val SLOW_CHECK_MS = 400L
    }
}
