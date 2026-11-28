package com.synder.cruise.settings.dto

import com.synder.cruise.settings.domain.SettingLevel
import jakarta.validation.Validation
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** A Save changes is checked change by change: a change with no key or too long a value refuses the whole save. */
class SettingBatchRequestValidationTest {
    private val validator = Validation.buildDefaultValidatorFactory().validator

    @Test
    fun `a settings page's save is refused for a change with no key or too long a value`() {
        val changes = listOf(SettingChange(key = ""), SettingChange(key = "k", value = tooLong))

        val refused = validator.validate(SettingBatchRequest(SettingLevel.PROJECT, changes))

        assertThat(refused.map { it.propertyPath.toString() }).containsExactlyInAnyOrder("changes[0].key", "changes[1].value")
        assertThat(validator.validate(SettingBatchRequest(SettingLevel.PROJECT, listOf(SettingChange(key = "k", value = "v"))))).isEmpty()
    }

    @Test
    fun `the platform admin panel's save is refused for a change with no key`() {
        val refused = validator.validate(PlatformSettingBatchRequest(listOf(SettingChange(key = " "))))

        assertThat(refused.map { it.propertyPath.toString() }).containsExactly("changes[0].key")
    }

    private companion object {
        val tooLong = "x".repeat(MAX_VALUE + 1)
    }
}
