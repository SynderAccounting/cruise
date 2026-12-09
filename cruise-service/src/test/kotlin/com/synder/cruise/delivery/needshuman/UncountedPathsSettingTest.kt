package com.synder.cruise.delivery.needshuman

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.needshuman.service.UncountedPathsSetting
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/** The files not counted in a pull request's growth are saved as patterns the guard can use, or refused saying why. */
class UncountedPathsSettingTest {
    private val setting = UncountedPathsSetting()
    private val key = DeliverySettingKeys.PR_GROWTH_UNCOUNTED_PATHS

    private fun refusal(value: String) = assertThatThrownBy { setting.validate(key, value) }.isInstanceOf(IllegalArgumentException::class.java)

    @Test
    fun `patterns are saved as they are, and so is no value at all`() {
        val patterns = """["*.lock", "package-lock.json", "migrations/", "/vendor/"]"""

        assertThat(setting.validate(key, patterns)).isEqualTo(patterns)
        assertThat(setting.validate(key, "")).isEmpty()
        assertThat(setting.validate(key, "[]")).isEqualTo("[]")
    }

    @Test
    fun `a value that is not a list of patterns is refused`() {
        refusal("*.lock").hasMessageContaining("a JSON array of patterns")
        refusal("""{"lock": "*.lock"}""").hasMessageContaining("a JSON array of patterns")
        refusal("""["*.lock", 7]""").hasMessageContaining("7 is not one")
    }

    @Test
    fun `a pattern that could not work is refused, saying why`() {
        refusal("""["*.lock", " "]""").hasMessageContaining("an empty pattern")
        refusal("""["**/migrations/"]""").hasMessageContaining("needs no **")
        refusal("""["*"]""").hasMessageContaining("every file")
        refusal("""["/*/"]""").hasMessageContaining("every file")
        refusal("""["${"a".repeat(201)}"]""").hasMessageContaining("longer than 200")
        refusal((1..101).joinToString(",", "[", "]") { "\"$it.lock\"" }).hasMessageContaining("at most 100")
    }

    @Test
    fun `another setting passes untouched`() {
        assertThat(setting.validate(DeliverySettingKeys.REVIEW_COMMENT_NOISE_RULES, "*")).isEqualTo("*")
    }
}
