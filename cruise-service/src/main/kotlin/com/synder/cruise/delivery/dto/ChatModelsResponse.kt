package com.synder.cruise.delivery.dto

/**
 * What a new chat can be started on (`GET /api/chat/models`): the engines the open project has connected that can run a
 * chat, each with the model names the platform offers for it. [refusal] says why no chat can start when there is none.
 */
data class ChatModelsResponse(
    val engines: List<ChatEngineModels>,
    val refusal: String? = null,
)
