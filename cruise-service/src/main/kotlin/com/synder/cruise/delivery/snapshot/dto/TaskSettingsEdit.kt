package com.synder.cruise.delivery.snapshot.dto

/**
 * `PUT /api/delivery/{taskId}/settings`: what the task keeps, changed for it alone, over version [baseVersion] — the one the
 * caller saw (required). [modelsByPhase]: the task's own `delivery.models-by-phase`, a JSON object as the setting holds it.
 * [useProject]: kept keys — `delivery.models-by-phase`, prompt keys — to take from the project as it is now. At least one of
 * the two, and no key in both.
 */
data class TaskSettingsEdit(
    val baseVersion: Int? = null,
    val modelsByPhase: String? = null,
    val useProject: List<String>? = null,
)
