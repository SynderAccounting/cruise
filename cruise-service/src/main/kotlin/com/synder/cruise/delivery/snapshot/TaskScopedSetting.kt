package com.synder.cruise.delivery.snapshot

/**
 * One setting a task runs on: its [key] and the [group] it is shown in. [kept]: the task keeps its snapshot's value and its
 * sessions run on that, whatever the project saves since; every other is recorded, and read live.
 */
data class TaskScopedSetting(
    val key: String,
    val group: TaskSettingGroup,
    val kept: Boolean = false,
)
