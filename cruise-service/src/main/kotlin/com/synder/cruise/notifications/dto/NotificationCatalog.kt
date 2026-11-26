package com.synder.cruise.notifications.dto

data class NotificationCatalog(
    val events: List<NotificationEventView>,
    val channels: List<NotificationChannelView>,
    val roles: List<LabelledValue>,
    val builtIns: List<BuiltInMessageView>,
    val phases: List<LabelledValue>,
    /** The names every event carries. */
    val taskFields: List<String>,
)
