package com.synder.cruise.settings.domain

import java.util.UUID

/**
 * Setting [key] was saved with a value on [level]: the row of organization [orgId], or of its project [projectId] — by a
 * settings page, or by the portal's own code through the same write. Told inside the write's transaction, so what a
 * listener writes in turn is committed, or rolled back, with it.
 */
data class SettingSaved(
    val key: String,
    val level: SettingLevel,
    val orgId: UUID?,
    val projectId: UUID?,
)
