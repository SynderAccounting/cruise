package com.synder.cruise.notifications

/** Whether a channel can be written to in the open project, and why not. */
data class ChannelAvailability(
    val connected: Boolean,
    val why: String? = null,
)
