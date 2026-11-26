package com.synder.cruise.security.dto

/**
 * Inviting the team: counted, never blocking — done once the organization ever sent an invitation or
 * has two members or more.
 */
data class TeamStep(
    override val done: Boolean,
    override val counted: Boolean = true,
) : ChecklistStep {
    override val id = "team"
    override val missing: List<String> get() = if (done) emptyList() else listOf(NO_ONE_INVITED)

    companion object {
        const val NO_ONE_INVITED = "No one invited yet"
    }
}
