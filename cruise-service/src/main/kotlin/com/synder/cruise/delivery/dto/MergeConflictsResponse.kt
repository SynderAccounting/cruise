package com.synder.cruise.delivery.dto

/**
 * What the card's Merge conflicts did. [started] is false when GitHub, asked again, no longer reports conflicts —
 * [message] says so, and [task] already carries the updated PR Info.
 */
data class MergeConflictsResponse(
    val started: Boolean,
    val message: String,
    val task: DeliveryTaskResponse,
)
