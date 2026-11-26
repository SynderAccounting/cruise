package com.synder.cruise.notifications

/** What a message does in one channel: whom it mentions there and, in Slack, where it goes. */
data class Destination(
    val mention: List<MentionRole> = emptyList(),
    val via: SlackVia? = null,
)
