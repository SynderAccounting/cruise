package com.synder.cruise.delivery.snapshot

import com.synder.cruise.delivery.snapshot.domain.SnapshotReason
import java.util.UUID

/**
 * A version of task [taskId]'s settings ([version], [reason], written by [author] — null for the portal itself) that changed
 * the text of the prompt keys [keys] its next session starts from. The task's owner, whose GitHub token that session works
 * under, is told ([com.synder.cruise.delivery.service.TaskPromptChangeNotices]).
 */
data class TaskPromptsChanged(
    val taskId: UUID,
    val version: Int,
    val reason: SnapshotReason,
    val author: String?,
    val keys: List<String>,
)
