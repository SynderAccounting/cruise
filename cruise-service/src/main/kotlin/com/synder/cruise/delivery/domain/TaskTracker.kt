package com.synder.cruise.delivery.domain

/**
 * Where a task reports its progress: its Jira issue — the issue key is the task's key, and the portal moves its
 * status, labels it, comments on it and reads it live — or nowhere outside Cruise: a task made in Cruise, whose status is
 * its phase and whose text is its own ([DeliveryTask.description]) — or its GitHub issue: its key is Cruise's
 * own, the issue is its primary [TaskLink], read live and told how the work goes.
 */
enum class TaskTracker {
    JIRA,
    NONE,
    GITHUB,
}
