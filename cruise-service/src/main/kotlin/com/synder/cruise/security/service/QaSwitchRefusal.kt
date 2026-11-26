package com.synder.cruise.security.service

/**
 * Why QA cannot be switched off — for an organization or for one project of it — while tasks sit in a QA phase: with QA
 * off nothing moves such a task on, and no page shows where it is. The sentence names the task, or counts them and names
 * the first few.
 */
internal object QaSwitchRefusal {
    /** How many of the tasks a refusal names; the rest are counted. */
    private const val MAX_NAMED = 5

    /** The refusal for the tasks [inQa], by key; null when there is none and QA may go. */
    fun of(inQa: List<String>): String? {
        if (inQa.isEmpty()) return null
        val named = inQa.take(MAX_NAMED).joinToString(", ") + if (inQa.size > MAX_NAMED) " and ${inQa.size - MAX_NAMED} more" else ""
        return if (inQa.size == 1) {
            "QA stays on: $named is in a QA phase. Finish its testing or take it back to Review first"
        } else {
            "QA stays on: ${inQa.size} tasks are in a QA phase ($named). Finish their testing or take them back to Review first"
        }
    }
}
