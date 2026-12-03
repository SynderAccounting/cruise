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
 * Watching a Claude run for its subscription's credit running out — and for the API refusing its token: the
 * CLI's word on the run pauses the token the run signed in with, once; the agent's own work, a rate limit and an overload
 * never do; a failed run with a line that looks like a limit and matches no pattern is told to the log once.
 */
class ClaudeCreditWatchTest {
    private val token = "sk-ant-oat01-acme-token-4f2c"
    private val task = UUID.randomUUID()
    private var tenant: Tenant? = TestTenancy.SEED
    private var patterns = """["(?i)credit balance is too low", "(?i)usage[ _]limit[ _]reached", "billing_error"]"""

    /** What a migration seeds for a refused token. */
    private var tokenPatterns = TOKEN_SEED

    /** Each record: the tenant, the fingerprint, the reason, the task. */
    private val recorded = mutableListOf<List<Any?>>()
    private val warnings = mutableListOf<String>()

    /** Each record's text a reset time is read from: the field that matched. */
    private val resets = mutableListOf<String?>()

    /** Each record's kind. */
    private val kinds = mutableListOf<ClaudePauseKind>()

    private val settings: DeliverySettingsResolver =
        mock(DeliverySettingsResolver::class.java) { call ->
            if (call.method.name != "getString") {
                null
            } else {
                when (call.arguments[0]) {
                    DeliverySettingKeys.CLAUDE_CREDIT_EXHAUSTED_PATTERNS -> patterns
                    DeliverySettingKeys.CLAUDE_INVALID_TOKEN_PATTERNS -> tokenPatterns
                    else -> call.arguments[1]
                }
            }
        }
    private val pauses: ClaudeCreditPauses =
        mock(ClaudeCreditPauses::class.java) { call ->
            if (call.method.name == "record") {
                recorded += listOf(call.arguments[0], call.arguments[1], call.arguments[2], call.arguments[3])
                resets += call.arguments[4] as String?
                kinds += call.arguments[5] as ClaudePauseKind
                ClaudeCreditPause(
                    orgId = SeedTenancy.ORG_ID,
                    tokenFingerprint = call.arguments[1] as String,
                    kind = call.arguments[5] as ClaudePauseKind,
                )
            } else {
                null
            }
        }
    private val projects: ProjectRepository =
        mock(ProjectRepository::class.java) { call ->
            if (call.method.name == "findById") {
                Optional.of(Project(orgId = SeedTenancy.ORG_ID, key = "main", name = "Main", storageKey = "seed-main"))
            } else {
                null
            }
        }
    private val watcher = ClaudeCreditWatch(settings, pauses, { tenant }, projects, warnings::add)

    private fun run() = requireNotNull(watcher.watch(mapOf(ClaudeProcessEnvironment.TOKEN to token, "PATH" to "/bin"), task))

    @Test
    fun `the CLI saying the credit is gone pauses the token the run signed in with, once, and gives the log the sentence`() {
        val run = run()

        assertThat(run.line("""{"type":"system","subtype":"init","model":"opus"}""")).isNull()
        val said = run.line("""{"type":"result","subtype":"success","is_error":true,"result":"Credit balance is too low"}""")
        val again = run.line("Credit balance is too low")
        run.ended(failed = true)

        assertThat(said).isEqualTo(
            "Claude's usage limit was reached — Main's queue is paused until a manager resumes it or replaces the token",
        )
        assertThat(again).isNull()
        assertThat(recorded).containsExactly(
            listOf(TestTenancy.SEED, ClaudeSubscription.fingerprintOf(token), "Credit balance is too low", task),
        )
        assertThat(warnings).isEmpty()
    }

    @Test
    fun `a pattern may name the CLI's own fields, and the reason is still the CLI's words`() {
        val run = run()

        run.line("""{"type":"result","is_error":true,"api_error":"usage_limit_reached","result":"You've hit your weekly limit"}""")

        assertThat(recorded.single()[2]).isEqualTo("You've hit your weekly limit")
    }

    @Test
    fun `the agent's own text and its tools' output pause nothing, whatever they quote`() {
        val run = run()

        run.line("""{"type":"assistant","message":{"content":[{"type":"text","text":"The API answers: credit balance is too low."}]}}""")
        run.line("""{"type":"user","message":{"content":[{"type":"tool_result","content":"throw Error('Credit balance is too low')"}]}}""")
        run.line("""{"type":"result","subtype":"success","is_error":false,"result":"Handled billing_error and the usage limit reached case."}""")
        run.ended(failed = false)

        assertThat(recorded).isEmpty()
        assertThat(warnings).isEmpty()
    }

    @Test
    fun `a rate limit or an overload pauses nothing, and a failed run says so once at WARN with its first such error`() {
        val run = run()

        run.line("""{"type":"system","subtype":"api_retry","attempt":1,"max_retries":10,"error_status":429,"error":"rate_limit"}""")
        run.line("Server is temporarily limiting requests")
        run.line("API Error: Repeated 529 Overloaded errors")
        run.ended(failed = true)

        assertThat(recorded).isEmpty()
        assertThat(warnings)
            .singleElement()
            .asString()
            .contains("A Claude run of Main failed with what looks like a limit")
            .contains("\"429 rate_limit\"")
            .contains("delivery.claude-credit-exhausted-patterns")
    }

    /**
     * Of Claude Code 2.1's lines only the CLI's error reports are read, field by field — never the
     * agent's task descriptions, nor the commands a run hitting its turn limit was refused — and a real usage-limit result
     * pauses, with the CLI's words as its reason.
     */
    @Test
    fun `what the agent wrote never pauses, whatever it quotes, and a real usage-limit result does`() {
        patterns = SEED
        val run = run()
        val phrase = "You've hit your weekly limit: usage limit reached"

        run.line(
            """{"type":"system","subtype":"task_started","task_id":"t1","tool_use_id":"toolu_1",""" +
                """"description":"Grep for '$phrase'","task_type":"local_bash","uuid":"u1","session_id":"s1"}""",
        )
        run.line(
            """{"type":"result","subtype":"error_max_turns","is_error":true,"num_turns":101,"permission_denials":[""" +
                """{"tool_name":"Bash","tool_use_id":"toolu_2","tool_input":{"command":"echo '$phrase'"}}],"uuid":"u2"}""",
        )
        run.line("""{"type":"result","subtype":"success","is_error":true,"result":"$phrase""")
        assertThat(recorded).describedAs("the agent's words, and a line cut short").isEmpty()

        val said =
            run.line(
                """{"type":"result","subtype":"success","is_error":true,"num_turns":1,""" +
                    """"result":"You've hit your weekly limit · resets 11am (UTC)","permission_denials":[],""" +
                    """"api_error_status":429,"api_error":"usage_limit_reached","uuid":"u3"}""",
            )

        assertThat(said).startsWith("Claude's usage limit was reached — Main's queue is paused")
        assertThat(recorded.single()[2]).isEqualTo("You've hit your weekly limit · resets 11am (UTC)")
    }

    /** A reset time is read from the field that matched, never from anywhere else on the line. */
    @Test
    fun `a reset time is read from the field that matched alone`() {
        patterns = SEED
        val run = run()

        run.line("""{"type":"result","is_error":true,"result":"Stopped at step 3|4102444800","api_error":"usage_limit_reached"}""")

        assertThat(resets).containsExactly("usage_limit_reached")
    }

    /** A rate-limit event and the CLI's plain lines are no error report: a failed run says nothing about a limit for them. */
    @Test
    fun `a failed run whose only limit words are a rate-limit event or plain lines logs no warning`() {
        val run = run()

        run.line("""{"type":"rate_limit_event","rate_limit_info":{"status":"allowed","rateLimitType":"five_hour","resetsAt":1761451200}}""")
        run.line("Server is temporarily limiting requests")
        run.ended(failed = true)

        assertThat(warnings).isEmpty()
    }

    /** A project's name that cannot be read is no failure of the run's reading: the pause stands and the log still says so. */
    @Test
    fun `a project that cannot be read leaves the pause's sentence, not a broken reading`() {
        val unreadable: ProjectRepository = mock(ProjectRepository::class.java) { error("database is down") }
        val run =
            requireNotNull(
                ClaudeCreditWatch(settings, pauses, { tenant }, unreadable, warnings::add).watch(
                    mapOf(ClaudeProcessEnvironment.TOKEN to token),
                    task,
                ),
            )

        val said = run.line("Credit balance is too low")

        assertThat(said).startsWith("Claude's usage limit was reached — the project's queue is paused")
        assertThat(recorded).hasSize(1)
    }

    @Test
    fun `a run that succeeded is not told about, however its CLI lines read`() {
        val run = run()

        run.line("Server is temporarily limiting requests")
        run.ended(failed = false)

        assertThat(warnings).isEmpty()
    }

    @Test
    fun `no token, no project or no pattern - nothing is watched`() {
        assertThat(watcher.watch(mapOf("PATH" to "/bin"), task)).isNull()
        assertThat(watcher.watch(mapOf(ClaudeProcessEnvironment.TOKEN to " "), task)).isNull()

        patterns = "[]"
        tokenPatterns = ""
        assertThat(watcher.watch(mapOf(ClaudeProcessEnvironment.TOKEN to token), task)).isNull()

        patterns = """["billing_error"]"""
        tenant = null
        assertThat(watcher.watch(mapOf(ClaudeProcessEnvironment.TOKEN to token), task)).isNull()
        tenant = Tenant.PLATFORM
        assertThat(watcher.watch(mapOf(ClaudeProcessEnvironment.TOKEN to token), task)).isNull()
    }

    @Test
    fun `a pause that cannot be recorded leaves the run's reading as it is, and says so`() {
        val failing: ClaudeCreditPauses =
            mock(ClaudeCreditPauses::class.java) { call -> if (call.method.name == "record") error("database is down") else null }
        val run =
            requireNotNull(
                ClaudeCreditWatch(settings, failing, { tenant }, projects, warnings::add).watch(
                    mapOf(ClaudeProcessEnvironment.TOKEN to token),
                    task,
                ),
            )

        assertThat(run.line("Credit balance is too low")).isNull()
        assertThat(warnings)
            .singleElement()
            .asString()
            .contains("Could not record")
            .contains("database is down")
    }

    @Test
    fun `a stored pattern that does not compile is skipped with a warning, and the rest still watch`() {
        patterns = """["(?i)credit (balance", "billing_error"]"""

        val run = run()
        run.line("""{"type":"system","subtype":"api_retry","error_status":400,"error":"billing_error"}""")

        assertThat(warnings).singleElement().asString().contains("is not a regular expression")
        assertThat(recorded).hasSize(1)
    }

    /**
     * What Claude Code 2.1.322 writes when the API refuses the subscription's token (captured 2026-11-23 with a token that
     * is no OAuth token): two retries it is still making, then the error it gave up with and the failed result, and exit
     * code 1. The retries pause nothing; the error pauses the token, once, until a manager replaces it or resumes it.
     */
    @Test
    fun `a token the API refuses pauses the token until it is replaced, and the retries before it pause nothing`() {
        val run = run()

        assertThat(run.line(refusedRetry(1))).isNull()
        assertThat(run.line(refusedRetry(2))).isNull()
        assertThat(recorded).isEmpty()
        val said = run.line(refusedError("Invalid bearer token"))
        val again = run.line(refusedResult("Invalid bearer token"))
        run.ended(failed = true)

        assertThat(said).isEqualTo(
            "Claude's subscription token was refused as invalid — Main's queue is paused until a manager resumes it or replaces the token",
        )
        assertThat(again).isNull()
        assertThat(kinds).containsExactly(ClaudePauseKind.INVALID_TOKEN)
        assertThat(recorded.single()[2]).isEqualTo("Failed to authenticate. API Error: 401 Invalid bearer token")
        assertThat(run.pausedKind).isEqualTo(ClaudePauseKind.INVALID_TOKEN)
        assertThat(warnings).isEmpty()
    }

    /** A token of the right shape that the API does not know (captured the same day): the failed result alone pauses it too. */
    @Test
    fun `a well-formed token the API does not know is refused the same way, by the failed result alone`() {
        val run = run()

        val said = run.line(refusedResult("OAuth access token is invalid."))

        assertThat(said).startsWith("Claude's subscription token was refused as invalid — Main's queue is paused")
        assertThat(kinds).containsExactly(ClaudePauseKind.INVALID_TOKEN)
    }

    /**
     * A refused token is read from the CLI's own error reports only: never a plain line — whatever printed it —, nor the
     * agent's words, its tools' output or the answer of a run that succeeded. A wrong pause would hold every project on
     * the token.
     */
    @Test
    fun `a refused token is read from the CLI's error reports alone`() {
        val run = run()

        run.line("API Error: 401 Invalid bearer token")
        run.line("""{"type":"assistant","message":{"content":[{"type":"text","text":"The client logs API Error: 401 authentication_failed."}]}}""")
        run.line("""{"type":"user","message":{"content":[{"type":"tool_result","content":"HTTP 401: Invalid bearer token"}]}}""")
        run.line("""{"type":"result","subtype":"success","is_error":false,"result":"Handled authentication_failed and API Error: 401."}""")
        run.ended(failed = false)

        assertThat(recorded).isEmpty()
        assertThat(run.pausedKind).isNull()
    }

    /** The usage limit is matched first: a line that names both pauses the token for its limit, which ends by itself. */
    @Test
    fun `a usage limit is matched before a refused token`() {
        val run = run()

        run.line("""{"type":"result","is_error":true,"result":"API Error: 401 · Credit balance is too low"}""")

        assertThat(kinds).containsExactly(ClaudePauseKind.USAGE_LIMIT)
    }

    @Test
    fun `with no refused-token pattern a refused token pauses nothing, and its usage limit is still watched`() {
        tokenPatterns = "[]"
        val run = run()

        assertThat(run.line(refusedError("Invalid bearer token"))).isNull()
        assertThat(run.line("Credit balance is too low")).isNotNull()
        assertThat(kinds).containsExactly(ClaudePauseKind.USAGE_LIMIT)
    }

    private companion object {
        /** The five patterns a migration seeds. */
        const val SEED =
            """["(?i)credit balance is too low", "(?i)usage[ _]limit[ _]reached", "(?i)hit your .{0,40}?(limit|budget)", """ +
                """"(?i)spend limit reached", "billing_error"]"""

        /** The patterns a migration seeds for a refused subscription token. */
        const val TOKEN_SEED =
            """["authentication_failed", "authentication_error", "(?i)invalid bearer token", "(?i)oauth access token is invalid", """ +
                """"(?i)api error: 401\\b"]"""

        /** An `api_retry` event of a refused token, as the CLI writes it while it still tries again. */
        fun refusedRetry(attempt: Int) =
            """{"type":"system","subtype":"api_retry","attempt":$attempt,"max_retries":10,"retry_delay_ms":508,""" +
                """"error_status":401,"error":"authentication_failed","session_id":"s1"}"""

        /** The error the CLI gave up with: a synthetic assistant message that names the API's refusal. */
        fun refusedError(said: String) =
            """{"type":"assistant","message":{"model":"<synthetic>","role":"assistant","type":"message",""" +
                """"content":[{"type":"text","text":"Failed to authenticate. API Error: 401 $said"}]},"parent_tool_use_id":null,""" +
                """"session_id":"s1","error":"authentication_failed","is_api_error_message":true,"api_error_status":401,""" +
                """"api_error_origin":"first_party"}"""

        /** The run's failed result — its subtype says success, its `is_error` says otherwise. */
        fun refusedResult(said: String) =
            """{"type":"result","subtype":"success","is_error":true,"num_turns":1,"terminal_reason":"api_error",""" +
                """"permission_denials":[],"api_error_status":401,"api_error_origin":"first_party",""" +
                """"result":"Failed to authenticate. API Error: 401 $said"}"""
    }
}
