package com.synder.cruise.delivery.engine

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper

/**
 * One Codex chat turn's `--json` events (`codex exec`, release 0.166 and later): the agent's messages are the answer, a
 * command it runs is shown while it works, and an `error` or a failed turn is the problem the chat is told when no answer
 * came. A line that is no event — the CLI's own words — is a problem too: with `--json` it prints events alone.
 */
internal class CodexChat(
    private val mapper: ObjectMapper,
) : ChatOutput {
    override fun line(rawLine: String): ChatLine? {
        val line = rawLine.trim()
        if (line.isEmpty()) return null
        val event =
            try {
                mapper.readTree(line)?.takeIf { it.isObject }
            } catch (_: Exception) {
                null
            } ?: return chatProblem(line.replace(LOG_STAMP, ""))?.let { ChatLine(problem = it) }
        val item = event["item"]
        return when (event.text("type")) {
            "item.completed" -> if (item?.text("type") == "agent_message") item.text("text")?.let { ChatLine(text = it + "\n\n") } else null
            "item.started" ->
                if (item?.text("type") ==
                    "command_execution"
                ) {
                    ChatLine(tool = "🔧 shell(${item.text("command").orEmpty().take(TOOL_LENGTH)})")
                } else {
                    null
                }
            // A retry the CLI announces is not yet a problem: the last one is, and it comes as an error of its own.
            "error" ->
                event.text("message")?.takeUnless { it.startsWith(RETRYING) }?.let {
                    chatProblem(it)?.let { said ->
                        ChatLine(problem = said)
                    }
                }
            "turn.failed" -> (event["error"]?.text("message") ?: "the turn failed").let { chatProblem(it)?.let { said -> ChatLine(problem = said) } }
            else -> null
        }
    }

    private fun JsonNode.text(field: String): String? = this[field]?.takeIf { it.isTextual }?.asText()?.takeIf { it.isNotBlank() }

    private companion object {
        const val TOOL_LENGTH = 120

        /** How the CLI's word of a retry begins: "Reconnecting... 2/5 (…)". */
        const val RETRYING = "Reconnecting..."

        /** The time a line of the CLI's own log begins with: without it, the same line said twice is one. */
        val LOG_STAMP = Regex("""^\d{4}-\d{2}-\d{2}T[\d:.]+Z\s+""")
    }
}
