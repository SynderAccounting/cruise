package com.synder.cruise.delivery.engine

/**
 * What one line of a chat turn's output adds: [text] of the agent's answer, a [tool] it called — shown while it works,
 * not kept — or a [problem] the CLI reported, which the chat is told when the turn ends with no answer.
 */
data class ChatLine(
    val text: String? = null,
    val tool: String? = null,
    val problem: String? = null,
)
