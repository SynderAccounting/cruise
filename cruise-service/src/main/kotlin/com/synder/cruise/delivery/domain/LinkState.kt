package com.synder.cruise.delivery.domain

/** What a linked item was when it was last read: still open, closed, or no longer there (deleted, moved out of reach). */
enum class LinkState {
    OPEN,
    CLOSED,
    GONE,
}
