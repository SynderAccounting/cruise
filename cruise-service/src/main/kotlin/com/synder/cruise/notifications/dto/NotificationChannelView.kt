package com.synder.cruise.notifications.dto

data class NotificationChannelView(
    val id: String,
    val title: String,
    val description: String,
    val connected: Boolean,
    /** Why it cannot be used now; null when it can. */
    val why: String?,
    /** The mention roles it resolves. */
    val roles: List<String>,
    val options: List<ChannelOptionView>,
    /** The settings section of its connection. */
    val connectionSection: String,
)
