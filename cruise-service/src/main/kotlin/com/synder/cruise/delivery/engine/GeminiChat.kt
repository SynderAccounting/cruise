package com.synder.cruise.delivery.engine

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper

/**
 * One Gemini chat turn's `stream-json` events (the CLI's release 0.68): the assistant's `message` pieces are the answer,
 * as they come; a tool it calls is shown while it works; an `error` event, a run that did not end in success, and the
 * CLI's own words outside the events — a quota it ran into, say — are the problem the chat is told when no answer came.
 * The first of them that reads like a quota's refusal ([quota], the platform's patterns) is told with what it means and
 * what to do ([GeminiQuotaPatterns.saidInChat]).
 */
internal class GeminiChat(
    private val mapper: ObjectMapper,
    private val quota: List<Regex> = emptyList(),
) : ChatOutput {
    /** Whether this turn's problems have said what a quota's refusal means. */
    private var quotaSaid = false

    override fun line(rawLine: String): ChatLine? {
        val line = rawLine.trim()
        if (line.isEmpty()) return null
        val event =
            try {
                mapper.readTree(line)?.takeIf { it.isObject }
            } catch (_: Exception) {
                null
            } ?: return problem(line)
        return when (event.text("type")) {
            "message" ->
                if (event.text("role") ==
                    "assistant"
                ) {
                    event["content"]
                        ?.takeIf { it.isTextual }
                        ?.asText()
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { ChatLine(text = it) }
                } else {
                    null
                }
            "tool_use" -> ChatLine(tool = "🔧 ${event.text("tool_name") ?: "?"}" + summary(event["parameters"]))
            "error" -> event.text("message")?.let(::problem)
            "result" ->
                event["error"]
                    ?.let { error -> listOfNotNull(error.text("type"), error.text("message")).joinToString(": ") }
                    ?.takeIf { it.isNotBlank() }
                    ?.let(::problem)
            else -> null
        }
    }

    /** [raw] — what the CLI reported — tidied for the chat; null when nothing of it is worth telling. */
    private fun problem(raw: String): ChatLine? {
        val said = chatProblem(raw) ?: return null
        if (quotaSaid || quota.none { it.containsMatchIn(raw) }) return ChatLine(problem = said)
        quotaSaid = true
        return ChatLine(problem = GeminiQuotaPatterns.saidInChat(said))
    }

    /** A tool's parameters in a few words, in brackets: the path, command or query it was called with. */
    private fun summary(parameters: JsonNode?): String {
        if (parameters == null) return ""
        val what = SUMMARY_KEYS.firstNotNullOfOrNull { parameters.text(it) } ?: return ""
        return "(${what.take(TOOL_LENGTH)})"
    }

    private fun JsonNode.text(field: String): String? = this[field]?.takeIf { it.isTextual }?.asText()?.takeIf { it.isNotBlank() }

    private companion object {
        val SUMMARY_KEYS = listOf("file_path", "absolute_path", "path", "command", "pattern", "query", "url", "prompt")
        const val TOOL_LENGTH = 120
    }
}
