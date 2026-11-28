package com.synder.cruise.shared.text

/**
 * Rules of the text people type that others are shown — in the admin's list, in emails: a person's name at sign-up, an
 * organization's name.
 */
object TextRules {
    /**
     * A text with no control character (Unicode Cc: NUL, tabs and line breaks included), whole — the pattern a field's
     * `@Pattern` takes as it is.
     */
    const val NO_CONTROL_CHARACTERS = "[^\\p{Cc}]*"

    private val noControlCharacters = Regex(NO_CONTROL_CHARACTERS)

    /** Whether [text] holds no control character ([NO_CONTROL_CHARACTERS]). */
    fun hasNoControlCharacters(text: String): Boolean = noControlCharacters.matches(text)
}
