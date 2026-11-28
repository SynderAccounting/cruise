package com.synder.cruise.delivery.snapshot.service

/** `POST /api/delivery/running-tasks/apply`: the kept [key] to apply to the tasks under way in [scope]. */
data class RunningTasksApply(
    val key: String? = null,
    val scope: RunningTasksScope? = null,
)
