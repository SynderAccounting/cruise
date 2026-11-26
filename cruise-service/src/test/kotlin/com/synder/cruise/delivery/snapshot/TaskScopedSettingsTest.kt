package com.synder.cruise.delivery.snapshot

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.settings.domain.SettingsCatalog
import com.synder.cruise.settings.domain.SettingsCategory
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The settings a task records: none may be a secret, and each is a key the catalog places. */
class TaskScopedSettingsTest {
    /** A snapshot, a run's drift and the task's Settings tab show every value whoever sees the task. */
    @Test
    fun `no task-scoped setting is a credential`() {
        for (key in TaskScopedSettings.keys) {
            val entry = SettingsCatalog.entry(key)
            assertThat(entry).describedAs("$key is in the catalog").isNotNull()
            assertThat(entry!!.category).describedAs(key).isNotEqualTo(SettingsCategory.INTEGRATION_TOKEN)
            assertThat(entry.encrypted).describedAs(key).isFalse()
        }
    }

    @Test
    fun `the 22 keys in the tab's groups`() {
        assertThat(TaskScopedSettings.keys).hasSize(22).doesNotHaveDuplicates()
        assertThat(TaskScopedSettings.entries.map { it.group }.distinct()).containsExactly(*TaskSettingGroup.entries.toTypedArray())
    }

    /** A task keeps the engine and model of each phase; every other setting it records and reads live. */
    @Test
    fun `a task keeps exactly the Model per phase`() {
        assertThat(TaskScopedSettings.keptKeys).containsExactly(DeliverySettingKeys.MODELS_BY_PHASE)
        assertThat(TaskScopedSettings.entries.filter { it.kept }.map { it.key }).containsExactly(DeliverySettingKeys.MODELS_BY_PHASE)
    }
}
