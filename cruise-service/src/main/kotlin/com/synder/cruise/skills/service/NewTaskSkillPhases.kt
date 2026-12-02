package com.synder.cruise.skills.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import org.springframework.stereotype.Component

/**
 * A new task's skills: while the project's "New tasks run with skills" is on
 * ([DeliverySettingKeys.NEW_TASKS_RUN_WITH_SKILLS], the default), each of its analysis and implementation phases
 * ([SkillPhases.NEW_TASK]) the project gives a skill its sessions can use ([ProjectMappedSkills.phasesWithSkills]) runs
 * with its skills; off, none does, and a person turns them on phase by phase. None for the root project, whose sessions
 * get no organization's skills. Read once, when the task is made.
 */
@Component
class NewTaskSkillPhases(
    private val mappedSkills: ProjectMappedSkills,
    private val settings: DeliverySettingsResolver,
) : NewTaskSkills {
    override fun phasesFor(taskPhases: List<DeliveryPhase>): List<DeliveryPhase> {
        if (!settings.getBoolean(DeliverySettingKeys.NEW_TASKS_RUN_WITH_SKILLS, true)) return emptyList()
        val withSkills = mappedSkills.phasesWithSkills()
        return taskPhases.filter { it in SkillPhases.NEW_TASK && it in withSkills }
    }
}
