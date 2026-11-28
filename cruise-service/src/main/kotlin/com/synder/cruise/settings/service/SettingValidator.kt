package com.synder.cruise.settings.service

/**
 * A check a setting's new value passes before [SettingsService] stores it. Answers the value to store — normalised — or
 * throws to refuse it, saying what is accepted. A validator answers every key it does not own unchanged.
 */
fun interface SettingValidator {
    fun validate(
        key: String,
        value: String,
    ): String
}
