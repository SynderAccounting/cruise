package com.synder.cruise.delivery.dto

/**
 * What a QA hand-over's answer is held to — the portal composes the two Jira fields from it, with these sections, these
 * texts for nothing, and these limits ([com.synder.cruise.delivery.service.JiraHandoverComposer]).
 */
data class AgentHandoverRules(
    /**
     * The lists the answer carries — those of the fields this portal's hand-over writes: `whatToTestOnTopOfTheTicket` and
     * `whatElseCouldBeAffected` for Notes for QA, `migrationConfig` for Migration config. A task that closes without QA is asked
     * for `migrationConfig` alone: its Notes for QA is the portal's own fixed text. A list not named is not read.
     */
    val lists: List<String>,
    /** The two Notes for QA sections, in their order: every answer fills both lists, empty or not. Empty when Notes for QA is off. */
    val qaSections: List<String>,
    /** What an empty section says. */
    val emptyQaSection: String,
    /** What Migration config says when the release needs nothing. */
    val noMigrations: String,
    /** The most items each list may have; more are cut. */
    val maxItems: Map<String, Int>,
    /** The most characters one item may have; longer ones are cut at a word. */
    val maxItemLength: Int,
)
