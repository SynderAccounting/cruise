package com.synder.cruise.notifications

/** Where a Slack message landed: the conversation and the message's ts — what a reply in its thread names. */
data class SlackMessageRef(
    val channelId: String,
    val ts: String,
)
