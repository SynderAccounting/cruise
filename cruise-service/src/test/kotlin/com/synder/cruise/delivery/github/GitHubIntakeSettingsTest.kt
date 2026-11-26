package com.synder.cruise.delivery.github

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/** The GitHub intake's settings with their defaults, and the label map checked as it is saved (ACME-1460). */
class GitHubIntakeSettingsTest {
    private val resolver = mock(DeliverySettingsResolver::class.java)
    private val intake = GitHubIntakeSettings(resolver)

    @Test
    fun `a blank label is none — every open issue — and a set one is trimmed`() {
        `when`(resolver.getString(DeliverySettingKeys.GITHUB_INTAKE_LABEL, "")).thenReturn("  ")
        assertThat(intake.label()).isNull()

        `when`(resolver.getString(DeliverySettingKeys.GITHUB_INTAKE_LABEL, "")).thenReturn(" ai ")
        assertThat(intake.label()).isEqualTo("ai")
    }

    @Test
    fun `the first label the map names picks the type, whatever its case, and none named is a Task`() {
        `when`(resolver.getStringMap(DeliverySettingKeys.GITHUB_INTAKE_TYPE_LABELS, GitHubIntakeSettings.DEFAULT_TYPE_LABELS))
            .thenReturn(mapOf("Bug" to "Bug", "feature" to "Story"))

        assertThat(intake.typeOf(listOf("cruise", "BUG"))).isEqualTo("Bug")
        assertThat(intake.typeOf(listOf("feature", "bug"))).isEqualTo("Story")
        assertThat(intake.typeOf(listOf("cruise"))).isEqualTo("Task")
    }

    @Test
    fun `the label map must be a JSON object of texts`() {
        assertThat(intake.validate(DeliverySettingKeys.GITHUB_INTAKE_TYPE_LABELS, """ {"bug": "Bug"} """)).isEqualTo("""{"bug": "Bug"}""")
        assertThat(intake.validate(DeliverySettingKeys.GITHUB_INTAKE_TYPE_LABELS, "")).isEmpty()
        assertThatThrownBy {
            intake.validate(DeliverySettingKeys.GITHUB_INTAKE_TYPE_LABELS, """["bug"]""")
        }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy {
            intake.validate(DeliverySettingKeys.GITHUB_INTAKE_TYPE_LABELS, """{"bug": 1}""")
        }.isInstanceOf(IllegalArgumentException::class.java)
        assertThat(intake.validate("delivery.other", " x ")).isEqualTo(" x ")
    }
}
