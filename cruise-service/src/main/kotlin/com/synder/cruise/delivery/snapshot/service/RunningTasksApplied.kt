package com.synder.cruise.delivery.snapshot.service

/** What `POST /api/delivery/running-tasks/apply` did: how many tasks took the project's ([applied]), how many kept their own ([skipped]). */
data class RunningTasksApplied(
    val applied: Int,
    val skipped: Int,
)
