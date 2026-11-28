package com.synder.cruise.delivery.prompts

import java.util.UUID

/**
 * A template's text with its placeholders filled, and what is wrong with a text someone wants to save.
 *
 * Rendering reproduces how the prompts were built as Kotlin raw strings: each template line carries the key's
 * [PromptKey.margin], a [PlaceholderMode.RAW] value goes in as is, a [PlaceholderMode.BLOCK] value's later lines carry
 * the margin too, the whole is trimmed of common indentation as `trimIndent()` does, and a [PlaceholderMode.LATE] value
 * goes in last. A multi-line RAW value (the flush-left context block) leaves nothing to trim, so the template's lines
 * keep the margin around it. A key with no margin ([PromptKey.PROJECT_RULES]) is used exactly as written.
 *
 * Each placeholder is replaced once in one pass and a value is never searched for placeholders, so a ticket containing
 * `{{SUMMARY}}` reaches the session as written. Only a name between the braces is a placeholder; `${{ secrets.TOKEN }}`
 * or `{{ .Values.image }}` is plain text.
 */
object PromptTemplateRenderer {
    const val MAX_LENGTH = 40_000

    /** A placeholder as written, spaces allowed (`{{ name }}`, which [problems] refuses). Anything else in double braces stays text. */
    private val TOKEN = Regex("""\{\{\s*([A-Za-z_][A-Za-z0-9_]*)\s*}}""")

    private val CANONICAL = Regex("""\{\{([A-Za-z_][A-Za-z0-9_]*)}}""")

    fun render(
        key: PromptKey,
        body: String,
        values: Map<String, String>,
    ): String {
        val margin = " ".repeat(key.margin)
        val marker = "@@late-${UUID.randomUUID()}-"
        val late = mutableListOf<String>()
        val indented = body.lines().joinToString("\n") { line -> if (line.isBlank()) line else margin + line }
        val substituted =
            CANONICAL.replace(indented) { match ->
                val placeholder = key.placeholder(match.groupValues[1]) ?: return@replace match.value
                val value = values[placeholder.name].orEmpty()
                when (placeholder.mode) {
                    PlaceholderMode.RAW -> value
                    PlaceholderMode.BLOCK -> value.replace("\n", "\n$margin")
                    PlaceholderMode.LATE -> {
                        late += value
                        "$marker${late.lastIndex}@@"
                    }
                }
            }
        // No margin, no raw string to emulate: the text keeps its own indentation.
        var rendered = if (key.margin == 0) substituted else "\n$substituted\n$margin".trimIndent()
        late.forEachIndexed { i, value -> rendered = rendered.replace("$marker$i@@", value) }
        return rendered
    }

    /**
     * What is wrong with [body] as [key]'s template, in words for its author; empty when nothing is. Refused: an empty
     * text, one over [MAX_LENGTH], an unknown or not exactly `{{NAME}}` placeholder, a REQUIRED one missing or repeated.
     */
    fun problems(
        key: PromptKey,
        body: String,
    ): List<String> {
        if (body.isBlank()) return listOf("The prompt is empty.")
        val problems = mutableListOf<String>()
        if (body.length > MAX_LENGTH) problems += "The prompt is ${body.length} characters long; at most $MAX_LENGTH are allowed."
        val tokens = TOKEN.findAll(body).map { it.value to it.groupValues[1] }.toList()
        tokens
            .filter { (written, name) -> key.placeholder(name) == null || written != "{{$name}}" }
            .map { it.first }
            .distinct()
            .forEach { written ->
                problems +=
                    "Unknown placeholder $written — this prompt's placeholders are ${key.placeholders.joinToString { it.token }.ifEmpty { "none" }}."
            }
        for (placeholder in key.placeholders.filter { it.required }) {
            val count = tokens.count { (written, _) -> written == placeholder.token }
            when {
                count == 0 -> problems += "${placeholder.token} is missing — it is required: ${placeholder.description}"
                count > 1 -> problems += "${placeholder.token} appears $count times — it must appear exactly once."
            }
        }
        return problems
    }

    fun normalize(body: String): String =
        body
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .trimEnd()
            .lines()
            .dropWhile { it.isBlank() }
            .joinToString("\n")
}
