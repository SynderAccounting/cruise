package com.synder.cruise.delivery.engine

import com.synder.cruise.delivery.config.DeliverySettingKeys
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/**
 * How long a pause of a Claude subscription lasts when the CLI gives no time its limit resets (auto-resume): a whole number
 * of minutes from 0 — only a manager's resume ends a pause — to a week, saved only when it is one.
 */
class ClaudePauseRetryTest {
    private val key = DeliverySettingKeys.CLAUDE_PAUSE_RETRY_MINUTES
    private val validator = ClaudePauseRetry()

    @Test
    fun `a whole number of minutes from 0 to a week is saved as that number, and an empty value as it is`() {
        assertThat(validator.validate(key, "60")).isEqualTo("60")
        assertThat(validator.validate(key, " 0 ")).isEqualTo("0")
        assertThat(validator.validate(key, "10080")).isEqualTo("10080")
        assertThat(validator.validate(key, "")).isEqualTo("")
    }

    @Test
    fun `anything else is refused, saying what is accepted`() {
        for (refused in listOf("-1", "10081", "1.5", "an hour", "99999999999")) {
            assertThatThrownBy { validator.validate(key, refused) }
                .describedAs(refused)
                .isInstanceOf(IllegalArgumentException::class.java)
                .hasMessageContaining("is a whole number of minutes from 0")
        }
    }

    @Test
    fun `another key passes untouched`() {
        assertThat(validator.validate(DeliverySettingKeys.BASE_BRANCH, " -1 ")).isEqualTo(" -1 ")
    }

    @Test
    fun `a stored value reads as its minutes, and one that is not a whole number in range as none`() {
        assertThat(ClaudePauseRetry.minutesOf("0")).isZero()
        assertThat(ClaudePauseRetry.minutesOf(" 90 ")).isEqualTo(90)
        assertThat(ClaudePauseRetry.minutesOf("")).isNull()
        assertThat(ClaudePauseRetry.minutesOf("-5")).isNull()
        assertThat(ClaudePauseRetry.minutesOf("10081")).isNull()
    }
}
