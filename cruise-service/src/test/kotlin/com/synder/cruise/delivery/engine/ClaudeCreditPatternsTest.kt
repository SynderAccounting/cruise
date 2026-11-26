package com.synder.cruise.delivery.engine

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.settings.BaselineReferenceData
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/** The patterns setting of a Claude credit running out: saved only when every pattern compiles. */
class ClaudeCreditPatternsTest {
    private val key = DeliverySettingKeys.CLAUDE_CREDIT_EXHAUSTED_PATTERNS
    private val validator = ClaudeCreditPatterns()

    /** The value a new installation starts with, read from the baseline's own file. */
    private val seeded = BaselineReferenceData.value(key)

    @Test
    fun `a JSON array of regular expressions is saved as it is, and so is an empty value`() {
        assertThat(validator.validate(key, seeded)).isEqualTo(seeded)
        assertThat(validator.validate(key, "[]")).isEqualTo("[]")
        assertThat(validator.validate(key, "")).isEqualTo("")
    }

    @Test
    fun `anything else is refused, naming the pattern that does not compile`() {
        assertThatThrownBy { validator.validate(key, "credit balance is too low") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("is a JSON array of regular expressions")
        assertThatThrownBy { validator.validate(key, """["ok", 7]""") }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { validator.validate(key, """["(?i)credit (balance"]""") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("\"(?i)credit (balance\" is not a regular expression")
    }

    @Test
    fun `another key passes untouched`() {
        assertThat(validator.validate(DeliverySettingKeys.BASE_BRANCH, "[not json")).isEqualTo("[not json")
    }

    @Test
    fun `a stored pattern that does not compile is skipped with a warning, and the others still count`() {
        val warnings = mutableListOf<String>()

        val patterns = ClaudeCreditPatterns.compile("""["(?i)credit (balance", "billing_error"]""", warnings::add)

        assertThat(patterns.map { it.pattern }).containsExactly("billing_error")
        assertThat(warnings).singleElement().asString().contains("is not a regular expression")
        assertThat(ClaudeCreditPatterns.compile("{}", warnings::add)).isEmpty()
        assertThat(ClaudeCreditPatterns.compile("", warnings::add)).isEmpty()
        assertThat(warnings).hasSize(2)
    }

    /**
     * The seed against what the Claude Code documentation and the CLI print: every credit, usage or spend limit that does
     * not pass by itself matches; a rate limit or an overload, which the CLI retries and which passes, matches nothing.
     */
    @Test
    fun `the seed matches a credit, usage or spend limit, never a rate limit or an overload`() {
        val patterns = ClaudeCreditPatterns.compile(seeded) { throw AssertionError(it) }
        val exhausted =
            listOf(
                "Credit balance is too low",
                """{"type":"result","subtype":"success","is_error":true,"result":"Your credit balance is too low to access the Anthropic API."}""",
                "Claude AI usage limit reached|1761451200",
                """{"type":"result","subtype":"success","is_error":true,"api_error_status":429,"api_error":"usage_limit_reached"}""",
                """{"type":"result","is_error":true,"result":"You've hit your weekly limit · resets 11am (UTC)"}""",
                "You’ve hit your session limit",
                "You've hit your Opus limit",
                "You've hit your org's monthly spend limit",
                "You've hit your team's shared budget",
                "spend limit reached",
                """{"type":"system","subtype":"api_retry","attempt":1,"error_status":400,"error":"billing_error"}""",
            )
        val transient =
            listOf(
                """{"type":"system","subtype":"api_retry","attempt":1,"max_retries":10,"error_status":429,"error":"rate_limit"}""",
                """{"type":"system","subtype":"api_retry","attempt":2,"max_retries":10,"error_status":529,"error":"overloaded"}""",
                "API Error: Repeated 529 Overloaded errors",
                "Request rejected (429)",
                "Server is temporarily limiting requests",
                "Opus is experiencing high load",
                """{"type":"result","subtype":"error_max_turns","is_error":true,"result":"Reached max turns (100)"}""",
            )

        exhausted.forEach { line -> assertThat(patterns.any { it.containsMatchIn(line) }).describedAs(line).isTrue() }
        transient.forEach { line -> assertThat(patterns.none { it.containsMatchIn(line) }).describedAs(line).isTrue() }
    }
}
