package com.synder.cruise.delivery.engine

import java.io.File

/**
 * One turn of a chat on an engine the portal runs by [AgentEngine.chatTurn]: the CLI's [command], how its [output]
 * reads, and — where the CLI writes one — the file its last message is left in.
 */
class ChatTurn(
    val command: List<String>,
    val output: ChatOutput,
    /** Where the CLI leaves its last message: the turn's answer whole, whatever its events were. Null when it leaves none. */
    val answer: File? = null,
)
