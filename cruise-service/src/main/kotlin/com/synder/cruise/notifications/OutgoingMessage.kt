package com.synder.cruise.notifications

/** A message as one channel gets it: rendered, with the destination its settings give that channel. */
data class OutgoingMessage(
    val event: NotificationEvent,
    val messageId: String,
    val text: String,
    val destination: Destination,
    val config: NotificationsConfig,
    /** Every field of the event, the task's own included — `taskUrl` for a channel that links the task. */
    val fields: Map<String, String>,
)
