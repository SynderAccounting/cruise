package com.synder.cruise.security.dto

/**
 * One step: [id] names it, [done] says whether it is, [counted] whether the progress counts it, and [missing] what is left
 * to do, in the words the page shows. Each kind of step carries its own few fields besides.
 */
sealed interface ChecklistStep {
    val id: String
    val done: Boolean
    val counted: Boolean
    val missing: List<String>
}
