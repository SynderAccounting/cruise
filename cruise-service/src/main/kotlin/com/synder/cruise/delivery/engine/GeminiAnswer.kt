package com.synder.cruise.delivery.engine

import com.fasterxml.jackson.databind.ObjectMapper

/**
 * One Gemini run's final answer, from its `stream-json` events: the last thing the assistant said — its `message`
 * pieces since the last tool it called, or, when it called one more tool after its last words, the words before that
 * call. What it said earlier is its account of the work, not its answer. Given whole when the run's `result` event says
 * it ended without an error; a run that failed has no answer.
 */
internal class GeminiAnswer(
    private val mapper: ObjectMapper,
) : AnswerReader {
    /** What the assistant has said since its last tool call. */
    private val said = StringBuilder()

    /** What it said before that call, kept while it has said nothing since. */
    private var before = ""

    override fun line(rawLine: String): String? {
        val line = rawLine.trim()
        if (!line.startsWith("{")) return null
        val event =
            try {
                mapper.readTree(line)
            } catch (_: Exception) {
                return null
            } ?: return null
        when (event["type"]?.asText()) {
            "message" -> if (event["role"]?.asText() == "assistant") event["content"]?.takeIf { it.isTextual }?.let { said.append(it.asText()) }
            "tool_use" -> {
                if (said.isNotBlank()) before = said.toString()
                said.setLength(0)
            }
            "result" ->
                return said
                    .toString()
                    .ifBlank { before }
                    .trim()
                    .takeIf { it.isNotEmpty() && event["error"] == null }
        }
        return null
    }
}
