package com.synder.cruise.delivery.snapshot

import com.synder.cruise.settings.dto.SettingSource

/**
 * A setting's value as a task records it: the raw string of the row that applies — as saved, empty included — and the level
 * that row is on ([from]); no row is `value: null, from: DEFAULT`, the reader's default in the code applying.
 */
data class SettingValue(
    val value: String?,
    val from: SettingSource,
) {
    /** Whether [other] is the same value from the same level — what a run's drift compares. */
    fun sameAs(other: SettingValue): Boolean = value == other.value && from == other.from

    /** As a snapshot and a run's drift store it: `{value, from}`. */
    fun toJson(): Map<String, Any?> = mapOf("value" to value, "from" to from.name)

    companion object {
        val DEFAULT = SettingValue(null, SettingSource.DEFAULT)
    }
}
