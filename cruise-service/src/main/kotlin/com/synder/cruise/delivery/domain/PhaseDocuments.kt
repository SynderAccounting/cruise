package com.synder.cruise.delivery.domain

/**
 * The document a phase leaves behind under `docs/{issueKey}` on the task's branch, by phase.
 *
 * One map because two ends have to agree on the name: whoever writes the document, and the card's
 * Documents tab, which looks for exactly these file names and shows nothing else. They disagreed once —
 * the QA agent wrote `qa-results.md` while the tab only ever knew the five names of the phases that run a
 * Claude session, so a report the agent was told had been saved was invisible everywhere in the portal.
 *
 * Declaration order is pipeline order: the tab lists documents in it.
 */
object PhaseDocuments {
    val byPhase: Map<DeliveryPhase, String> =
        linkedMapOf(
            DeliveryPhase.RESEARCH to "research.md",
            DeliveryPhase.DESIGN to "design.md",
            DeliveryPhase.PLAN to "plan.md",
            DeliveryPhase.IMPLEMENT to "implement.md",
            DeliveryPhase.REVIEW to "review.md",
            // The QA phases run no session; these are written by a QA agent's report, or by hand.
            DeliveryPhase.PREPARATION to "qa-preparation.md",
            // The name today's reports already carry; kept so a branch's history stays one file.
            DeliveryPhase.TESTING to "qa-results.md",
            DeliveryPhase.TEST_RESULT to "qa-test-result.md",
        )

    /** The document name for [phase]; null for DONE, which produces none. */
    fun of(phase: DeliveryPhase): String? = byPhase[phase]

    /**
     * The headings an analysis document is made of, in order — the shape the phase prompt asks a local
     * session for, and the shape the work order asks an external analyst agent for.
     *
     * Here rather than in the prompt text because both executors have to produce the same document: an
     * agent on another machine never reads [com.synder.cruise.delivery.service.PhasePromptBuilder],
     * so a list kept only there would be a list the external half could only copy and let drift.
     *
     * Only the three analysis phases have one. IMPLEMENT and REVIEW write prose about work they did, and
     * the QA documents belong to whoever tested.
     */
    val sectionsByPhase: Map<DeliveryPhase, List<String>> =
        linkedMapOf(
            DeliveryPhase.RESEARCH to
                listOf(
                    "Overview",
                    "Affected Components",
                    "Data Flow (as-is)",
                    "Integrations",
                    "Existing Logic",
                    "Constraints / Risks",
                ),
            DeliveryPhase.DESIGN to
                listOf(
                    "Visual References (if any)",
                    "Solution Overview",
                    "Architecture Changes",
                    "Components Impact",
                    "Data Flow (to-be)",
                    "Diagrams (optional)",
                    "Trade-offs",
                    "Risks",
                ),
            DeliveryPhase.PLAN to
                listOf(
                    "Target Files",
                    "Logic Changes",
                    "Breaking Changes",
                    "Impact Map",
                    "Integration Points",
                    "Unit Tests Plan",
                    "Success Metrics (Definition of Done)",
                    "Scope Estimate (files count, estimated lines)",
                    "Decomposition (if guardrail triggered)",
                ),
        )

    /** [sectionsByPhase] for [phase]; empty for a phase whose document has no fixed shape. */
    fun sectionsOf(phase: DeliveryPhase): List<String> = sectionsByPhase[phase].orEmpty()

    /** The sections as the prompt and the brief print them — one markdown heading per line. */
    fun sectionHeadings(phase: DeliveryPhase): String = sectionsOf(phase).joinToString("\n") { "# $it" }

    /** The documents of the [phases] that come before [phase] in the pipeline — what a phase builds on. */
    fun before(
        phase: DeliveryPhase,
        phases: Collection<DeliveryPhase> = DeliveryPhase.entries,
    ): List<String> = byPhase.filterKeys { it < phase && it in phases }.values.toList()

    /**
     * What a run of [phase] is handed in its work order: the documents before it, plus its own previous version when
     * it is to revise it ([amend]) — a review round always is, since review.md is rewritten whole every round. A
     * start-over gets only the earlier ones: its own previous version is the work being thrown away.
     */
    fun handedTo(
        phase: DeliveryPhase,
        amend: Boolean,
        phases: Collection<DeliveryPhase> = DeliveryPhase.entries,
    ): List<String> = before(phase, phases) + if (amend) listOfNotNull(of(phase)) else emptyList()
}
