package com.synder.cruise.notifications

/**
 * A message's text: `{{name}}` is replaced by the event's field of that name. Pure string work. A name the event does not
 * carry is refused when the setting is saved ([unknown]) and left empty when a message is sent.
 */
object MessageTemplate {
    private val PLACEHOLDER = Regex("""\{\{\s*([A-Za-z][A-Za-z0-9]*)\s*\}\}""")

    fun placeholders(text: String): Set<String> = PLACEHOLDER.findAll(text).map { it.groupValues[1] }.toSet()

    /** The names [text] uses that [event] does not carry. */
    fun unknown(
        text: String,
        event: EventType,
    ): Set<String> = placeholders(text) - event.fields.toSet()

    fun render(
        text: String,
        fields: Map<String, String>,
    ): String = PLACEHOLDER.replace(text) { fields[it.groupValues[1]].orEmpty() }
}
