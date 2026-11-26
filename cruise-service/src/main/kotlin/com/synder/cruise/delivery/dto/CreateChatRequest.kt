package com.synder.cruise.delivery.dto

data class CreateChatRequest(
    val title: String,
    val repos: List<String>,
    /** The engine to start the chat on — one of `GET /api/chat/models`; left out: the first of them. */
    val engine: String? = null,
    /** The model to start it on — one of the names offered for the engine; left out: the one the CLI takes by itself. */
    val model: String? = null,
)
