package com.synder.cruise.skills.service

import com.synder.cruise.delivery.domain.DeliveryPhase

/** Which phases a new task of the open project starts with its skills on ([com.synder.cruise.delivery.domain.DeliveryTask.skillPhases]). */
fun interface NewTaskSkills {
    /** Of [taskPhases], those to run with their skills, in the task's order; none when the project says so. */
    fun phasesFor(taskPhases: List<DeliveryPhase>): List<DeliveryPhase>
}
