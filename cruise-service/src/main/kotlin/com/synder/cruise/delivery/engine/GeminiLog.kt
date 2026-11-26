package com.synder.cruise.delivery.engine

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper

/**
 * One Gemini run's `stream-json` events as its session's log (the events of the CLI's release 0.68). The agent's text
 * comes as `message` events of the assistant's, a piece each, cut wherever the model's stream was: the pieces are joined
 * and logged line by line, the last unfinished line once something else happens — a tool is called, the run ends. A tool's
 * call is `→ name(what)`, a tool that failed says so, the CLI's own warnings and errors are named as such, and the last
 * event says how the run ended. Left out: the prompt echoed back (a `message` of the user's), a tool's output, the opening
 * event's session id. A line that is no event — the CLI's own words on stderr — is logged as it is.
 *
 * A quota Google refused a call for ([quota], the platform's patterns) is the CLI's to retry, and its lines read like a
 * failure: the first one is followed, once a run, by what they mean ([GeminiQuotaPatterns.SAID_IN_LOG]). A run that ends —
 * or fails — with such a refusal the last thing its CLI reported is said to have stopped on the quota, not on its work
 * ([GeminiQuotaPatterns.STOPPED_ON_IT]).
 */
internal class GeminiLog(
    private val mapper: ObjectMapper,
    private val quota: List<Regex> = emptyList(),
) : OutputFormat {
    /** The agent's text since its last line break. */
    private val unfinished = StringBuilder()

    /** Whether this run's log has said what a quota's refusal means: once is enough for a CLI that keeps retrying. */
    private var quotaExplained = false

    /** Whether a quota's refusal is the last thing the CLI reported — nothing of the agent's work has come since. */
    private var onQuota = false

    /** Whether the log has said the run stopped on the quota. */
    private var stopSaid = false

    override fun line(rawLine: String): String {
        val line = rawLine.trim()
        if (line.isEmpty()) return ""
        val event =
            try {
                mapper.readTree(line)?.takeIf { it.isObject }
            } catch (_: Exception) {
                null
            } ?: return after(reported(line))
        return when (event["type"]?.asText()) {
            "message" -> if (event["role"]?.asText() == "assistant") text(event["content"]?.asText().orEmpty()) else ""
            "init" -> after(event.text("model")?.let { "[session started] model: $it" } ?: "[session started]")
            "tool_use" -> working(after(toolCall(event)))
            "tool_result" -> if (event["status"]?.asText() == "error") after("✗ tool failed: ${failure(event)}") else ""
            "error" -> after(reported("[Gemini ${event.text("severity") ?: "error"}] ${event.text("message").orEmpty()}".trimEnd()))
            "result" -> after(result(event))
            // The one object `--output-format json` prints, should a binary be started that way.
            null -> after(event.text("response") ?: event.text("text") ?: line)
            else -> ""
        }
    }

    /** The output is over: the line still waiting, and — for a run that never said how it ended — that it stopped on a quota. */
    override fun end(): String = after(stoppedOnQuota())

    /**
     * [own] — the CLI's own words: a line outside the events, or an `error` event's. One that reads like a quota's refusal
     * is followed, the first time in a run, by what it means.
     */
    private fun reported(own: String): String {
        if (quota.none { it.containsMatchIn(own) }) return own
        onQuota = true
        if (quotaExplained) return own
        quotaExplained = true
        return "$own\n${GeminiQuotaPatterns.SAID_IN_LOG}"
    }

    /** [logged], of an event that is the agent's work — its text, a tool it calls: whatever quota it met is behind it. */
    private fun working(logged: String): String {
        onQuota = false
        return logged
    }

    /** That the run stopped on a quota — said once, and only while a quota's refusal is the last thing it reported. */
    private fun stoppedOnQuota(): String {
        if (!onQuota || stopSaid) return ""
        stopSaid = true
        return GeminiQuotaPatterns.STOPPED_ON_IT
    }

    /** [piece] joins the text; what it completed — every line up to the last break — is logged, the rest waits. */
    private fun text(piece: String): String {
        if (piece.isNotBlank()) onQuota = false
        unfinished.append(piece)
        val lastBreak = unfinished.lastIndexOf("\n")
        if (lastBreak < 0) return ""
        val complete = unfinished.substring(0, lastBreak)
        unfinished.delete(0, lastBreak + 1)
        return said(complete)
    }

    /** [own] after the text still waiting for its line break: something else happened, so that line is over. */
    private fun after(own: String): String {
        val waiting = said(unfinished.toString())
        unfinished.setLength(0)
        return listOf(waiting, own).filter { it.isNotEmpty() }.joinToString("\n")
    }

    private fun said(text: String): String =
        text
            .trim('\n', '\r')
            .trimEnd()
            .takeIf { it.isNotBlank() }
            ?.let { "[Gemini] $it" }
            .orEmpty()

    private fun toolCall(event: JsonNode): String {
        val name = event.text("tool_name") ?: "?"
        val what = event["parameters"]?.let(::summary).orEmpty()
        return "→ $name" + if (what.isNotEmpty()) "($what)" else ""
    }

    /** A tool's parameters in a few words: the path, command or query it was called with. */
    private fun summary(parameters: JsonNode): String {
        for (key in SUMMARY_KEYS) parameters.text(key)?.let { return it.take(SUMMARY_LENGTH) }
        return parameters
            .firstOrNull { it.isTextual }
            ?.asText()
            ?.take(SUMMARY_LENGTH)
            .orEmpty()
    }

    private fun failure(event: JsonNode): String = (event["error"]?.text("message") ?: event.text("output") ?: "no reason given").take(FAILURE_LENGTH)

    private fun result(event: JsonNode): String {
        val status = event.text("status") ?: "complete"
        val error = event["error"]?.let { e -> listOfNotNull(e.text("type"), e.text("message")).joinToString(": ") }.orEmpty()
        val ended = "[Result: $status]" + if (error.isNotEmpty()) " $error" else ""
        // A run that ended without an error got past whatever quota it met; one that failed on it is told so.
        if (error.isEmpty()) return working(ended)
        if (quota.any { it.containsMatchIn(error) }) onQuota = true
        return listOf(ended, stoppedOnQuota()).filter { it.isNotEmpty() }.joinToString("\n")
    }

    private fun JsonNode.text(field: String): String? = this[field]?.takeIf { it.isTextual }?.asText()?.takeIf { it.isNotBlank() }

    private companion object {
        val SUMMARY_KEYS = listOf("file_path", "absolute_path", "path", "command", "pattern", "query", "url", "prompt")
        const val SUMMARY_LENGTH = 200
        const val FAILURE_LENGTH = 300
    }
}
