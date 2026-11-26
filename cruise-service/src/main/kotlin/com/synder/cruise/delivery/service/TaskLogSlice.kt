package com.synder.cruise.delivery.service

/** What [TaskLog.since] hands a follower: [text] starts at character [from] of a log [length] characters long. */
data class TaskLogSlice(
    val text: String,
    val from: Int,
    val length: Int,
    val epoch: Int,
)
