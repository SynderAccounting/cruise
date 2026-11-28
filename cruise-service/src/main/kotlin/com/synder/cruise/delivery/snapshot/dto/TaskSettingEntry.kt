package com.synder.cruise.delivery.snapshot.dto

import com.synder.cruise.delivery.snapshot.SettingValue
import com.synder.cruise.delivery.snapshot.TaskSettingGroup

/**
 * A task-scoped setting: what the next session uses, what the snapshot recorded, and the project's value now. [kept]: the
 * task keeps the snapshot's value, and `next` is it; [setForTask]: that value is the task's own (`from: TASK`), set for it
 * alone — not a difference from the project, a change made for the task.
 */
data class TaskSettingEntry(
    val key: String,
    val group: TaskSettingGroup,
    val next: SettingValue,
    val snapshot: SettingValue?,
    val backend: SettingValue,
    val kept: Boolean,
    val setForTask: Boolean,
)
