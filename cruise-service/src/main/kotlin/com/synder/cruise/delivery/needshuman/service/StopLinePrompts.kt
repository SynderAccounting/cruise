package com.synder.cruise.delivery.needshuman.service

/**
 * What a phase's prompt tells a local session about stopping its task for a person ([StopLines]). The external agents'
 * briefs say the same in their own words (agent-briefs/analyst.md and implement.md).
 */
object StopLinePrompts {
    /** The block for a phase whose document is [document], under `docs/[issueKey]`; Implement's also asks for [planConflict]. */
    fun block(
        issueKey: String,
        document: String,
        planConflict: Boolean = false,
    ): String = stopBlock(issueKey, document) + if (planConflict) planConflictBlock(issueKey, document) else ""

    private fun planConflictBlock(
        issueKey: String,
        document: String,
    ): String =
        """


        When your change departs from docs/$issueKey/plan.md — something the plan does not ask for, or done another way —
        say so in docs/$issueKey/$document too, on a line of its own that begins with these words:

        PLAN CONFLICT: <what departs from the plan, and why>

        Cruise then stops the task for a person to decide whether it goes on this way.
        """.trimIndent()

    private fun stopBlock(
        issueKey: String,
        document: String,
    ): String =
        """


        ================================================================
        WHEN YOU CANNOT GO ON WITHOUT A PERSON
        ================================================================
        When this phase cannot be done properly without a person — access or an account you do not have, a decision
        only a person can take, a request you must not carry out — say so in docs/$issueKey/$document (write the file
        if you have not), on a line of its own that begins with these words:

        NEEDS HUMAN: <what you need from a person, and why>

        Cruise then stops the task, its autopilot too, and tells the task's people; a person lets Cruise go on or
        takes the task over. Do as much of the phase as you can first. A question you can settle with an assumption
        you state is not one: it stays an open question in the document.
        """.trimIndent()
}
