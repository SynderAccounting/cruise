package com.synder.cruise.delivery.engine

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.ClaudeCreditPause
import com.synder.cruise.delivery.domain.ClaudePauseKind
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TestTenancy
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock

/**
 * Watching a Claude run that signs in with an API key: the credit's patterns pause the key for its
 * credit, the invalid-key patterns for a refused key, the rate-limit patterns for a rate limit the CLI gave up on — never
 * for a retry it is still making —, each a pause of its own kind under the key's fingerprint. A subscription's run is
 * watched for its usage limit and a refused token: no invalid-key or rate-limit pattern counts for it, nor a refused
 * token's for a key. The patterns are the ones migrations seed.
 */
class ClaudeApiKeyWatchTest {
    private val key = "sk-ant-api03-acme-key-77aa"
    private val token = "sk-ant-oat01-acme-token-4f2c"
    private val task = UUID.randomUUID()
    private val tenant: Tenant = TestTenancy.SEED

    /** Each record: the fingerprint, the reason and the kind. */
    private val recorded = mutableListOf<Triple<Any?, Any?, Any?>>()
    private val warnings = mutableListOf<String>()

    private val seeded =
        mapOf(
            DeliverySettingKeys.CLAUDE_CREDIT_EXHAUSTED_PATTERNS to
                """["(?i)credit balance is too low", "(?i)usage[ _]limit[ _]reached", "(?i)hit your .{0,40}?(limit|budget)", "(?i)spend limit reached", "billing_error"]""",
            DeliverySettingKeys.CLAUDE_INVALID_KEY_PATTERNS to
                """["(?i)invalid api key", "(?i)invalid x-api-key", "authentication_error", "(?i)api error: 401\\b"]""",
            DeliverySettingKeys.CLAUDE_RATE_LIMIT_PATTERNS to
                """["(?i)request rejected \\(429\\)", "rate_limit_error", "(?i)api error: 429\\b", "(?i)repeated 529 overloaded", "overloaded_error"]""",
            DeliverySettingKeys.CLAUDE_INVALID_TOKEN_PATTERNS to
                """["authentication_failed", "authentication_error", "(?i)invalid bearer token", "(?i)oauth access token is invalid", "(?i)api error: 401\\b"]""",
        )

    /** The settings read: the patterns the migrations seed. */
    private val read = mutableListOf<String>()
    private val settings: DeliverySettingsResolver =
        mock(DeliverySettingsResolver::class.java) { call ->
            if (call.method.name == "getString") {
                read += call.arguments[0] as String
                seeded[call.arguments[0]]
            } else {
                null
            }
        }
    private val pauses: ClaudeCreditPauses =
        mock(ClaudeCreditPauses::class.java) { call ->
            if (call.method.name == "record") {
                recorded += Triple(call.arguments[1], call.arguments[2], call.arguments[5])
                ClaudeCreditPause(
                    orgId = SeedTenancy.ORG_ID,
                    tokenFingerprint = call.arguments[1] as String,
                    kind = call.arguments[5] as ClaudePauseKind,
                )
            } else {
                null
            }
        }
    private val main = Project(orgId = SeedTenancy.ORG_ID, key = "main", name = "Main", storageKey = "seed-main")
    private val projects: ProjectRepository =
        mock(ProjectRepository::class.java) { call -> if (call.method.name == "findById") Optional.of(main) else null }
    private val watcher = ClaudeCreditWatch(settings, pauses, { tenant }, projects, warnings::add)

    private fun onKey() = requireNotNull(watcher.watch(mapOf(ClaudeProcessEnvironment.API_KEY to key, "PATH" to "/bin"), task))

    private fun onSubscription() = requireNotNull(watcher.watch(mapOf(ClaudeProcessEnvironment.TOKEN to token, "PATH" to "/bin"), task))

    @Test
    fun `a key's credit running out pauses the key for its credit, under the key's fingerprint`() {
        val said = onKey().line("""{"type":"result","subtype":"success","is_error":true,"result":"Credit balance is too low"}""")

        assertThat(said).isEqualTo("Claude's API key ran out of credit — Main's queue is paused until a manager resumes it or replaces the key")
        assertThat(recorded).containsExactly(Triple(ClaudeSubscription.fingerprintOf(key), "Credit balance is too low", ClaudePauseKind.CREDIT))
    }

    @Test
    fun `a key the API refuses pauses the key until it is replaced`() {
        val plain = onKey().line("Invalid API key · Fix external API key")
        val event =
            onKey().line(
                """{"type":"assistant","error":{"type":"authentication_error","message":"invalid x-api-key"},""" +
                    """"message":{"content":[{"type":"text","text":"Please run /login · API Error: 401 Invalid authentication credentials"}]}}""",
            )

        assertThat(plain).isEqualTo(REFUSED)
        assertThat(event).isNotNull()
        assertThat(recorded.map { it.third }).containsExactly(ClaudePauseKind.INVALID_KEY, ClaudePauseKind.INVALID_KEY)
    }

    @Test
    fun `a rate limit the CLI is still retrying pauses nothing, and one it gave up on pauses the key`() {
        val run = onKey()

        assertThat(run.line("""{"type":"system","subtype":"api_retry","attempt":3,"error_status":429,"error":"rate_limit_error"}""")).isNull()
        assertThat(run.line("""{"type":"system","subtype":"api_retry","attempt":1,"error_status":529,"error":"overloaded_error"}""")).isNull()
        assertThat(recorded).isEmpty()

        val gaveUp = run.line("""{"type":"result","is_error":true,"result":"API Error: Request rejected (429) · Too Many Requests"}""")
        assertThat(gaveUp).startsWith("Claude's API key hit its rate limit, or the API was overloaded — Main's queue is paused")
        assertThat(recorded.single().third).isEqualTo(ClaudePauseKind.RATE_LIMIT)

        onKey().line("""{"type":"result","is_error":true,"result":"API Error: Repeated 529 Overloaded errors"}""")
        assertThat(recorded.last().third).isEqualTo(ClaudePauseKind.RATE_LIMIT)
    }

    /**
     * An API key's kinds never read a retry the CLI is still making, whatever it names — it may yet pass —; a rate limit
     * reads only the run's own error reports, never a plain line. A subscription's usage limit reads both, as before.
     */
    @Test
    fun `a key's pauses ignore retries, and its rate limit ignores plain lines`() {
        val run = onKey()

        assertThat(run.line("""{"type":"system","subtype":"api_retry","attempt":1,"error":"authentication_error"}""")).isNull()
        assertThat(run.line("""{"type":"system","subtype":"api_retry","attempt":1,"error":"billing_error"}""")).isNull()
        assertThat(run.line("API Error: 429 rate_limit_error")).isNull()
        assertThat(run.line("Repeated 529 Overloaded errors")).isNull()
        assertThat(recorded).isEmpty()
        assertThat(run.pausedKind).isNull()

        val retried = onSubscription().line("""{"type":"system","subtype":"api_retry","attempt":1,"error":"billing_error"}""")
        assertThat(retried).describedAs("a subscription reads a retry as before").isNotNull()
        assertThat(recorded.single().third).isEqualTo(ClaudePauseKind.USAGE_LIMIT)
    }

    @Test
    fun `the watch says which kind of pause it recorded`() {
        val run = onKey()

        run.line("Invalid API key · Fix external API key")

        assertThat(run.pausedKind).isEqualTo(ClaudePauseKind.INVALID_KEY)
        assertThat(
            read,
        ).describedAs("a key's run reads no refused token's patterns").doesNotContain(DeliverySettingKeys.CLAUDE_INVALID_TOKEN_PATTERNS)
    }

    /**
     * The seed organization runs by its subscription: it is watched for its usage limit and a refused token — never for a
     * key's refusal or rate limit.
     */
    @Test
    fun `a subscription's run is watched for its usage limit and a refused token alone`() {
        val run = onSubscription()

        assertThat(run.line("Invalid API key · Fix external API key")).isNull()
        assertThat(run.line("""{"type":"result","is_error":true,"result":"API Error: Request rejected (429) · Too Many Requests"}""")).isNull()
        assertThat(recorded).isEmpty()
        assertThat(read).containsExactly(DeliverySettingKeys.CLAUDE_CREDIT_EXHAUSTED_PATTERNS, DeliverySettingKeys.CLAUDE_INVALID_TOKEN_PATTERNS)

        run.line("""{"type":"result","is_error":true,"result":"Credit balance is too low"}""")
        val usageLimit = Triple(ClaudeSubscription.fingerprintOf(token), "Credit balance is too low", ClaudePauseKind.USAGE_LIMIT)
        assertThat(recorded.single()).isEqualTo(usageLimit)
    }

    @Test
    fun `the agent's own words about keys and rate limits pause nothing`() {
        val run = onKey()

        run.line(
            """{"type":"assistant","message":{"content":[{"type":"text","text":"The client throws authentication_error on an invalid API key."}]}}""",
        )
        run.line("""{"type":"user","message":{"content":[{"type":"tool_result","content":"429 rate_limit_error: Request rejected (429)"}]}}""")
        run.line("""{"type":"result","subtype":"success","is_error":false,"result":"Handled overloaded_error and rate_limit_error."}""")
        run.ended(failed = false)

        assertThat(recorded).isEmpty()
        assertThat(warnings).isEmpty()
    }

    private companion object {
        const val REFUSED = "Claude's API key was refused as invalid — Main's queue is paused until a manager resumes it or replaces the key"
    }
}
