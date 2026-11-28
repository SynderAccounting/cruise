package com.synder.cruise.delivery.snapshot.service

/**
 * `GET /api/delivery/running-tasks/reach`: of the tasks under way, how many keep a value or template of the key that is not
 * what their project has now ([differ]) — [setForTask] of them have it set for the task alone and keep it.
 */
data class RunningTasksReach(
    val differ: Int,
    val setForTask: Int,
)
