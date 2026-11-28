package com.synder.cruise.notifications.dto

data class BuiltInMessageView(
    val id: String,
    val event: String,
    val text: String,
    val to: Map<String, DestinationView>,
    /** Channels it always goes to. */
    val fixed: List<String>,
)
