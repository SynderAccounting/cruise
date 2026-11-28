package com.synder.cruise.security.dto

/** The organization's name and website, which the wizard set: always done. */
data class ProfileStep(
    val summary: String,
    override val done: Boolean = true,
    override val counted: Boolean = true,
    override val missing: List<String> = emptyList(),
) : ChecklistStep {
    override val id = "profile"
}
