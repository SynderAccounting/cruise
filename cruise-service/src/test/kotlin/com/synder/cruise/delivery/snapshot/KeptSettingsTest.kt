package com.synder.cruise.delivery.snapshot

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.snapshot.domain.SnapshotReason
import com.synder.cruise.delivery.snapshot.domain.TaskSettingsSnapshot
import com.synder.cruise.delivery.snapshot.repository.TaskSettingsSnapshotRepository
import com.synder.cruise.settings.dto.SettingSource
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock

/** A snapshot version is read back as it was stored, whatever release wrote it. */
class KeptSettingsTest {
    private val kept = KeptSettings(mock(TaskSettingsSnapshotRepository::class.java), ObjectMapper(), mock(OwnTransaction::class.java))

    /** Versions written while the CI toggle had a second key name it in a `fallback` field, which nothing reads now. */
    @Test
    fun `a version that names a fallback key still reads`() {
        val stored =
            """
            {
              "${DeliverySettingKeys.PR_FIX_CI}": {"value": "false", "from": "ORG", "fallback": "delivery.an-old-key"},
              "${DeliverySettingKeys.TDD_REQUIRED}": {"value": "true", "from": "PROJECT"}
            }
            """.trimIndent()

        val values = kept.valuesOf(TaskSettingsSnapshot(UUID.randomUUID(), 1, SnapshotReason.START, stored, "{}"))

        assertThat(values).containsExactlyInAnyOrderEntriesOf(
            mapOf(
                DeliverySettingKeys.PR_FIX_CI to SettingValue("false", SettingSource.ORG),
                DeliverySettingKeys.TDD_REQUIRED to SettingValue("true", SettingSource.PROJECT),
            ),
        )
    }
}
