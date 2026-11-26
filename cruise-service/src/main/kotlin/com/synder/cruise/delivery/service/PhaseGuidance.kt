package com.synder.cruise.delivery.service

/**
 * A human instruction a phase run carries into its prompt — and which of the two kinds it is.
 *
 * Both used to travel as a bare "feedback" string, so a chat brief reached the agent under the
 * rework heading: "your previous output was reviewed and needs revision", on a phase that had produced
 * nothing yet. The kind is what the prompt and the task log branch on.
 */
data class PhaseGuidance(
    val text: String,
    val kind: Kind,
) {
    enum class Kind {
        /** Request Changes, or a full-rework relaunch: the phase produced something and it needs revising. */
        CHANGES,

        /** A chat brief: what a fresh phase is given to start from. */
        BRIEF,
    }

    companion object {
        /** [text] as a change request, or null when there is nothing to pass on. */
        fun changes(text: String?): PhaseGuidance? = of(text, Kind.CHANGES)

        /** [text] as a chat brief, or null when there is nothing to pass on. */
        fun brief(text: String?): PhaseGuidance? = of(text, Kind.BRIEF)

        private fun of(
            text: String?,
            kind: Kind,
        ): PhaseGuidance? = text?.trim()?.takeIf { it.isNotEmpty() }?.let { PhaseGuidance(it, kind) }
    }
}
