package com.synder.cruise.security.service

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.settings.domain.PlatformSettingKeys
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/** The project cap: a whole number from 1, seeded 5, and the sentence that refuses one more. */
class ProjectCapTest {
    private val cap = ProjectCap()
    private val key = PlatformSettingKeys.MAX_PROJECTS_PER_ORGANIZATION

    @Test
    fun `the cap is a whole number from 1, saved as such, and empty is the default`() {
        assertThat(cap.validate(key, " 7 ")).isEqualTo("7")
        assertThat(cap.validate(key, "")).isEmpty()
        for (refused in listOf("0", "-1", "five", "2.5")) {
            assertThatThrownBy { cap.validate(key, refused) }
                .describedAs(refused)
                .isInstanceOf(IllegalArgumentException::class.java)
                .hasMessage("$key is a whole number of projects from 1, not \"$refused\"")
        }
        assertThat(cap.validate("delivery.base-branch", "anything")).isEqualTo("anything")
    }

    @Test
    fun `a row nobody could save reads as the default`() {
        val settings = mock(DeliverySettingsResolver::class.java)

        `when`(settings.getInt(key, ProjectCap.DEFAULT)).thenReturn(0)
        assertThat(ProjectCap.of(settings)).isEqualTo(5)
        `when`(settings.getInt(key, ProjectCap.DEFAULT)).thenReturn(12)
        assertThat(ProjectCap.of(settings)).isEqualTo(12)
    }

    @Test
    fun `the refusal names the organization and the cap`() {
        assertThat(ProjectCap.refusal("Acme Ltd", 5, 5))
            .isEqualTo("Acme Ltd has 5 projects, the most an organization may have — ask the Cruise team for more.")
        assertThat(ProjectCap.refusal("Acme Ltd", 7, 5))
            .isEqualTo("Acme Ltd has 7 projects, and 5 is the most an organization may have — ask the Cruise team for more.")
    }
}
