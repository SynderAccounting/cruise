package com.synder.cruise.security.service

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.settings.domain.PlatformSettingKeys
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/** The limit on the organizations one person creates: a whole number from 1 to 100, seeded 3, and its refusal. */
class OrganizationsPerPersonTest {
    private val limit = OrganizationsPerPerson()
    private val key = PlatformSettingKeys.ORGANIZATIONS_PER_PERSON

    @Test
    fun `the limit is a whole number from 1 to 100, saved as such, and empty is the default`() {
        assertThat(limit.validate(key, " 7 ")).isEqualTo("7")
        assertThat(limit.validate(key, "100")).isEqualTo("100")
        assertThat(limit.validate(key, "")).isEmpty()
        for (refused in listOf("0", "101", "-1", "three", "2.5")) {
            assertThatThrownBy { limit.validate(key, refused) }
                .describedAs(refused)
                .isInstanceOf(IllegalArgumentException::class.java)
                .hasMessage("$key is a whole number of organizations from 1 to 100, not \"$refused\"")
        }
        assertThat(limit.validate("delivery.base-branch", "anything")).isEqualTo("anything")
    }

    @Test
    fun `a row nobody could save reads as the default`() {
        val settings = mock(DeliverySettingsResolver::class.java)

        `when`(settings.getInt(key, OrganizationsPerPerson.DEFAULT)).thenReturn(0)
        assertThat(OrganizationsPerPerson.of(settings)).isEqualTo(3)
        `when`(settings.getInt(key, OrganizationsPerPerson.DEFAULT)).thenReturn(500)
        assertThat(OrganizationsPerPerson.of(settings)).isEqualTo(3)
        `when`(settings.getInt(key, OrganizationsPerPerson.DEFAULT)).thenReturn(5)
        assertThat(OrganizationsPerPerson.of(settings)).isEqualTo(5)
    }

    @Test
    fun `the refusal says the limit`() {
        assertThat(OrganizationsPerPerson.refusal(3)).isEqualTo("You can create up to 3 organizations")
        assertThat(OrganizationsPerPerson.refusal(1)).isEqualTo("You can create up to 1 organization")
    }
}
