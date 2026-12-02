package com.synder.cruise.delivery.process

import com.synder.cruise.skills.domain.RunSkills
import java.io.File

/**
 * What a run of the open project gets of its organization's library of skills when it opens ([ProjectAgentRuns.openAt]):
 * its project's Claude `skills/` made what the project's phases are given, and the revisions of the collections those
 * lead through, held for the run until [OpenedSkills.close] — every launcher's run opens there, whatever its engine.
 */
fun interface RunSkillsOpener {
    /**
     * The skills of a run of the open project, whose directory is [projectRoot]: from [given], the project's mapping as the
     * run's prompt was written with it, else read now. Never throws.
     */
    fun open(
        projectRoot: File,
        given: RunSkills?,
    ): OpenedSkills

    companion object {
        /** No library: tests that run no organization's skills. */
        val NONE = RunSkillsOpener { _, _ -> OpenedSkills.NONE }
    }
}
