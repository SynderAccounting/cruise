package com.synder.cruise.delivery.dto

/**
 * A task's session log, or what came since a follower last read it: [log] starts at character [from] of a log [length]
 * characters long, replaced whole [epoch] times so far. Hand [length] and [epoch] back as `after` and `epoch` to read on.
 */
data class TaskLogResponse(
    val log: String,
    val from: Int,
    val length: Int,
    val epoch: Int,
)
