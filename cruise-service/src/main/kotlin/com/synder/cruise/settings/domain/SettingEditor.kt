package com.synder.cruise.settings.domain

/** How a settings page edits a value. A custom editor is named `CUSTOM:<editor>` — the UI's own for that kind of value. */
object SettingEditor {
    const val TEXT = "TEXT"
    const val NUMBER = "NUMBER"
    const val TOGGLE = "TOGGLE"
    const val JSON = "JSON"

    /** Multi-line text written as Markdown. */
    const val MARKDOWN = "MARKDOWN"

    /** A number of milliseconds, shown and typed in minutes. */
    const val MINUTES_FROM_MS = "MINUTES_FROM_MS"

    /** A secret: written, never shown — the page says whether one is set. Stored encrypted. */
    const val SECRET = "SECRET"
    const val MULTISELECT = "MULTISELECT"

    private const val CUSTOM = "CUSTOM:"

    val PLAIN: Set<String> = setOf(TEXT, NUMBER, TOGGLE, JSON, MARKDOWN, MINUTES_FROM_MS, SECRET, MULTISELECT)

    fun custom(name: String): String = CUSTOM + name

    fun isKnown(editor: String): Boolean = editor in PLAIN || (editor.startsWith(CUSTOM) && editor.length > CUSTOM.length)
}
