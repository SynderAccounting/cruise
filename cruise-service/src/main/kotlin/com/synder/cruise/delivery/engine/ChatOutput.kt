package com.synder.cruise.delivery.engine

/** One chat turn's output, read line by line in order; made anew for each turn. Null for a line that adds nothing. */
fun interface ChatOutput {
    fun line(rawLine: String): ChatLine?
}
