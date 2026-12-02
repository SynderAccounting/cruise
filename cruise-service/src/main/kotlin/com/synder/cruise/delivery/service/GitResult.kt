package com.synder.cruise.delivery.service

/**
 * How a git command ended: [ok] when it exited with 0, its [exitCode] and all it printed, token-scrubbed. [timedOut] when its
 * time limit stopped it; [stoppedBy] the reason when its watch did ([ProcessWatch]).
 */
data class GitResult(
    val ok: Boolean,
    val exitCode: Int,
    val output: String,
    val timedOut: Boolean = false,
    val stoppedBy: String? = null,
)
