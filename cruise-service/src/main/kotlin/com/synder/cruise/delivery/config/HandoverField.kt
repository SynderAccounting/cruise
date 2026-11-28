package com.synder.cruise.delivery.config

/**
 * A Jira field the QA hand-over can fill. What goes into each is the portal's — the composer's sections, limits and texts
 * for nothing; whether a portal fills it at all, and into which of its Jira's custom fields, is that portal's Settings.
 */
enum class HandoverField(
    val label: String,
    val settingKey: String,
) {
    QA_NOTES("Notes for QA", DeliverySettingKeys.QA_HANDOVER_NOTES_FIELD),
    MIGRATION_CONFIG("Migration config", DeliverySettingKeys.QA_HANDOVER_MIGRATION_FIELD),
}
