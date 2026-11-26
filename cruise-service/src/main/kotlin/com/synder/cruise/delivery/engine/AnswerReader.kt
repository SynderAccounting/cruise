package com.synder.cruise.delivery.engine

/** One run's final answer, read from its raw output line by line ([AgentEngine.answerReader]). */
fun interface AnswerReader {
    /** The agent's final answer, whole, when [rawLine] completes it; null for every other line. */
    fun line(rawLine: String): String?
}
