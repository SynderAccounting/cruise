package com.synder.cruise.delivery.domain

/**
 * The stage of work a phase belongs to — what the card frames with a dashed border, and what every
 * "is this task in QA?" rule is written against now that QA is three phases rather than one.
 *
 * Declaration order is pipeline order, and a group's phases are contiguous within it (PhaseGroupTest
 * holds both). DONE belongs to no group: it is the terminal state, not a stage of work.
 */
enum class PhaseGroup(
    val label: String,
    val phases: List<DeliveryPhase>,
) {
    ANALYSIS("Analysis", listOf(DeliveryPhase.RESEARCH, DeliveryPhase.DESIGN, DeliveryPhase.PLAN)),
    DEVELOPMENT("Development", listOf(DeliveryPhase.IMPLEMENT, DeliveryPhase.REVIEW)),
    QA("QA", listOf(DeliveryPhase.PREPARATION, DeliveryPhase.TESTING, DeliveryPhase.TEST_RESULT)),
    ;

    companion object {
        private val BY_PHASE: Map<DeliveryPhase, PhaseGroup> =
            entries.flatMap { group -> group.phases.map { it to group } }.toMap()

        fun of(phase: DeliveryPhase): PhaseGroup? = BY_PHASE[phase]
    }
}

/** The group this phase belongs to; null for DONE. */
val DeliveryPhase.group: PhaseGroup?
    get() = PhaseGroup.of(this)

/** Shorthand for the check that used to read `phase == DeliveryPhase.QA`. */
val DeliveryPhase.isQaPhase: Boolean
    get() = group == PhaseGroup.QA

/**
 * RESEARCH, DESIGN and PLAN — the phases whose whole output is a document under `docs/{issueKey}`, and
 * which an external analyst agent serves as one family (its queue, its work order and its report are
 * shaped by the document, not by a pull request).
 */
val DeliveryPhase.isAnalysisPhase: Boolean
    get() = group == PhaseGroup.ANALYSIS
