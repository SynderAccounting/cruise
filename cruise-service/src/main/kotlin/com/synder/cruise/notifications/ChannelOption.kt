package com.synder.cruise.notifications

/** A choice a channel offers a message, besides whom it mentions: Slack's "To". */
data class ChannelOption(
    val name: String,
    val label: String,
    val values: List<Pair<String, String>>,
)
