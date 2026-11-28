package com.synder.cruise.delivery.dto

/** One engine a chat can start on: its [id] for the request, its [displayName] for the page, the [models] offered for it. */
data class ChatEngineModels(
    val id: String,
    val displayName: String,
    val models: List<String>,
)
