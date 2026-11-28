package com.synder.cruise.delivery.config

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/** The base branch is a project's own to name: nothing stands in for one it did not set. */
class BaseBranchTest {
    private val settings = mock(DeliverySettingsResolver::class.java)

    private fun set(value: String?) {
        `when`(settings.getString(DeliverySettingKeys.BASE_BRANCH, "")).thenReturn(value)
    }

    @Test
    fun `a named branch is read as it is, without the space around it`() {
        set(" develop ")

        assertThat(BaseBranch.of(settings)).isEqualTo("develop")
        assertThat(BaseBranch.require(settings)).isEqualTo("develop")
    }

    @Test
    fun `no row, an empty row and a blank one are the same - not set - and work that needs it says where to set it`() {
        for (unset in listOf(null, "", "   ")) {
            set(unset)

            assertThat(BaseBranch.of(settings)).describedAs("\"$unset\"").isNull()
            assertThatThrownBy { BaseBranch.require(settings) }
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessage("Set the base branch in Project settings → Repositories & branches")
        }
    }
}
