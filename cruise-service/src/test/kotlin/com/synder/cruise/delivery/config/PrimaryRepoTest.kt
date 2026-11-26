package com.synder.cruise.delivery.config

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/** The primary repository has no fallback: the seed project's `core` was the code's default, which no other organization has. */
class PrimaryRepoTest {
    private val settings = mock(DeliverySettingsResolver::class.java)

    private fun set(value: String?) = `when`(settings.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn(value)

    @Test
    fun `a set primary repository is read as it is saved, trimmed`() {
        set(" core ")

        assertThat(PrimaryRepo.of(settings)).isEqualTo("core")
        assertThat(PrimaryRepo.require(settings)).isEqualTo("core")
        assertThat(PrimaryRepo.orderOf(settings)).isEqualTo("core")
    }

    @Test
    fun `no row, a blank one and an unstubbed read are all not set - never core`() {
        for (value in listOf("", "   ", null)) {
            set(value)

            assertThat(PrimaryRepo.of(settings)).describedAs("$value").isNull()
            assertThat(PrimaryRepo.orderOf(settings)).describedAs("$value").isEmpty()
            assertThatThrownBy { PrimaryRepo.require(settings) }
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessage("Set the primary repository in Project settings → Repositories & branches")
        }
    }
}
