package com.synder.cruise.delivery.prompts.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.prompts.PromptTemplates
import java.util.UUID

/** The templates a session of a project is rendered with. A function so a test hands fixed ones in. */
fun interface PromptTemplateSource {
    /** [projectId]'s templates; the code's own for no project (a test's task, which belongs to none). */
    fun forProject(projectId: UUID?): PromptTemplates

    /**
     * The templates a session of [task] is rendered with: the ones it keeps from its settings snapshot — a change
     * to its project's or organization's after reaches the tasks that start afterwards — and its project's for a task with
     * no snapshot. Here, its project's: a source that keeps nothing.
     */
    fun forTask(task: DeliveryTask): PromptTemplates = forProject(task.projectId)
}
