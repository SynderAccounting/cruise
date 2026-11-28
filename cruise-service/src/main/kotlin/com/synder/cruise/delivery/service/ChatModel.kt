package com.synder.cruise.delivery.service

/** The engine and the model a chat is started on, as its starter picked them; both null: Claude, on its CLI's own model. */
data class ChatModel(
    val engine: String?,
    val model: String?,
)
