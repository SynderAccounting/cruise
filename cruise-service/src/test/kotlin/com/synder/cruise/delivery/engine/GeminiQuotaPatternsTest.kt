package com.synder.cruise.delivery.engine

import com.synder.cruise.delivery.config.DeliverySettingKeys
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/**
 * What a quota's refusal reads like is Google's wording, so it is the platform's setting: a list an administrator saves is
 * checked, and one that cannot be read recognises nothing — a session's log is then the CLI's words alone, never a failure.
 */
class GeminiQuotaPatternsTest {
    private val patterns = GeminiQuotaPatterns()
    private val key = DeliverySettingKeys.GEMINI_QUOTA_PATTERNS

    @Test
    fun `a list of regular expressions is saved as it stands, and so is an empty value`() {
        val value = """["(?i)exceeded your current quota","(?i)quota exceeded for metric"]"""

        assertThat(patterns.validate(key, value)).isEqualTo(value)
        assertThat(patterns.validate(key, "")).isEmpty()
        assertThat(patterns.validate("delivery.another-key", "not json")).describedAs("not this validator's key").isEqualTo("not json")
    }

    @Test
    fun `a value that is no list, or holds no regular expression, is refused with what is wrong`() {
        assertThatThrownBy { patterns.validate(key, "quota") }.hasMessageContaining("is a JSON array of regular expressions")
        assertThatThrownBy { patterns.validate(key, """["(unclosed"]""") }.hasMessageContaining("\"(unclosed\" is not a regular expression")
    }

    @Test
    fun `a row that cannot be read recognises nothing and says so, and a bad pattern is skipped`() {
        val warned = mutableListOf<String>()

        assertThat(GeminiQuotaPatterns.compile("", warned::add)).isEmpty()
        assertThat(warned).isEmpty()
        assertThat(GeminiQuotaPatterns.compile("{}", warned::add)).isEmpty()
        assertThat(warned.single()).contains("is not a JSON array of strings")
        warned.clear()

        val compiled = GeminiQuotaPatterns.compile("""["(unclosed","(?i)quota"]""", warned::add)

        assertThat(compiled.map { it.pattern }).containsExactly("(?i)quota")
        assertThat(warned.single()).contains("\"(unclosed\" is not a regular expression")
    }
}
