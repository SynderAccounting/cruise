package com.synder.cruise.delivery.docs

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class DocumentStorageTargetsTest {
    private val settings: DeliverySettingsResolver = mock(DeliverySettingsResolver::class.java)
    private val targets = DocumentStorageTargets(settings)

    private fun configured(vararg names: String) {
        `when`(settings.getList(anyString(), anyList())).thenReturn(names.toList())
    }

    @Test
    fun `each target can be selected on its own`() {
        configured("S3")
        assertThat(targets.s3()).isTrue()
        assertThat(targets.local()).isFalse()
        assertThat(targets.git()).isFalse()

        configured("LOCAL")
        assertThat(targets.local()).isTrue()
        assertThat(targets.s3()).isFalse()

        configured("GITHUB")
        assertThat(targets.git()).isTrue()
        assertThat(targets.anyContentStore()).isFalse()
    }

    @Test
    fun `several at once is the point of the setting`() {
        configured("S3", "LOCAL", "GITHUB")

        assertThat(targets.s3()).isTrue()
        assertThat(targets.local()).isTrue()
        assertThat(targets.git()).isTrue()
        assertThat(targets.anyContentStore()).isTrue()
    }

    @Test
    fun `names are matched regardless of case and surrounding space`() {
        configured(" s3 ", "Github")

        assertThat(targets.s3()).isTrue()
        assertThat(targets.git()).isTrue()
    }

    @Test
    fun `an unknown entry is ignored, not fatal`() {
        configured("S3", "DROPBOX")

        assertThat(targets.s3()).isTrue()
        assertThat(targets.local()).isFalse()
        assertThat(targets.git()).isFalse()
    }

    /** A document reaches a branch or a bucket only where someone chose that: with nothing chosen it stays in the portal's folder. */
    @Test
    fun `nothing chosen, or nothing usable, is the portal's own folder`() {
        configured()
        assertThat(targets.local()).isTrue()
        assertThat(targets.git()).isFalse()
        assertThat(targets.s3()).isFalse()

        configured("DROPBOX")
        assertThat(targets.local()).isTrue()
        assertThat(targets.git()).isFalse()
    }

    @Test
    fun `the default handed to the settings resolver is LOCAL`() {
        `when`(settings.getList(DeliverySettingKeys.DOC_STORAGE_TARGETS, listOf("LOCAL"))).thenReturn(listOf("LOCAL"))

        assertThat(targets.local()).isTrue()
        assertThat(targets.git()).isFalse()
    }
}
