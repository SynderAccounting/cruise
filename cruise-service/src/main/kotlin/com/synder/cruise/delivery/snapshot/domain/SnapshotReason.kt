package com.synder.cruise.delivery.snapshot.domain

/**
 * Why a snapshot version was taken: version 1 at the task's first start ([START]), or at the next run of a task already under
 * way ([MID_TASK]); a later version when the task's owner or a manager took the project's settings into it ([USE_PROJECT]),
 * changed what the task keeps for it alone or took one item of the project's ([EDIT]), or when a save of the project's was
 * applied to the tasks under way ([PROJECT_APPLIED]).
 */
enum class SnapshotReason { START, MID_TASK, USE_PROJECT, EDIT, PROJECT_APPLIED }
