package com.synder.cruise.delivery.domain

/** Whether a chat turn (one agent response) is in flight. Guards against concurrent turns on one chat. */
enum class ChatTurnStatus {
    IDLE,
    RUNNING,
    FAILED,
}
