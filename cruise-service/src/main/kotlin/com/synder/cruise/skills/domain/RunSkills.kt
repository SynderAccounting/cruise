package com.synder.cruise.skills.domain

import com.synder.cruise.delivery.domain.DeliveryPhase
import java.util.UUID

/**
 * A project's mapping as one run gets it, read once: every phase's skills with their state settled as its sessions can use
 * them ([mapped]), and whether its sessions run tests ([runTests]). A phase session's prompt and log line, its project's
 * skill links and what its sandbox shows all come from the same reading, so they agree whatever changes meanwhile.
 */
data class RunSkills(
    val mapped: List<MappedSkill>,
    val runTests: Boolean,
) {
    /** The skills the project gives [phase], whatever their state. */
    fun forPhase(phase: DeliveryPhase): List<MappedSkill> = mapped.filter { it.phase == phase }

    /** Each skill a session can use, once, whatever phases have it: what the project's `skills/` links to. */
    fun usable(): List<MappedSkill> = mapped.filter { it.usable(runTests) }.distinctBy { it.skillId }

    /** The skills a session of each phase can use, by phase; a phase given none is not there. */
    fun usableByPhase(): Map<DeliveryPhase, List<MappedSkill>> = mapped.filter { it.usable(runTests) }.groupBy { it.phase }

    /**
     * What a task's log says [phase] runs with when its skills are on: the skills its prompt lists, required first, then the
     * offered ones the task turns off ([skipped]) — or why there are none.
     */
    fun summaryFor(
        phase: DeliveryPhase,
        skipped: Set<UUID> = emptySet(),
    ): String {
        val given = forPhase(phase)
        if (given.isEmpty()) return NONE_GIVEN
        val off = given.filter { it.mode == SkillMode.OFFER && it.skillId in skipped }
        val usable = (given - off.toSet()).filter { it.usable(runTests) }
        if (usable.isEmpty() && off.isEmpty()) return NONE_USABLE
        val (required, offered) = usable.partition { it.mode == SkillMode.REQUIRE }
        return listOfNotNull(
            required.takeIf { it.isNotEmpty() }?.joinToString(", ", prefix = "required ") { it.name },
            offered.takeIf { it.isNotEmpty() }?.joinToString(", ", prefix = "offered ") { it.name },
            off.takeIf { it.isNotEmpty() }?.joinToString(", ", prefix = "turned off for this task: ") { it.name },
        ).joinToString("; ")
    }

    companion object {
        /** No skill: a run of no project, or of the root project, whose sessions get none of an organization's. */
        val NONE = RunSkills(emptyList(), runTests = true)

        /** What a task's log says of a phase the project gives no skill. */
        const val NONE_GIVEN = "the project gives the phase no skill"

        /** What it says of a phase whose skills none can be used now. */
        const val NONE_USABLE = "none of the skills the project gives the phase can be used now: its Phases & skills page says why"
    }
}
