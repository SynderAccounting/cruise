package com.synder.cruise.delivery.needshuman.service

import com.synder.cruise.delivery.domain.DeliveryTask
import org.springframework.stereotype.Component

/**
 * Raises the flags an agent's stop lines ask for ([StopLines]): one a kind and repository, its lines together, so two
 * `NEEDS HUMAN:` lines in one document are one stop that says both.
 */
@Component
class AgentStopLineFlags(
    private val needsHumanFlagsService: NeedsHumanFlagsService,
) {
    /**
     * Raises a flag on [task] for the stop lines in [texts] — what [agent] wrote, each with the repository it wrote about
     * (null: the task as a whole). True when [texts] had any, raised now or standing already.
     */
    fun raise(
        task: DeliveryTask,
        texts: List<Pair<String?, String>>,
        agent: String,
    ): Boolean {
        val lines = texts.flatMap { (repo, text) -> StopLines.parse(text).map { repo to it } }
        lines
            .groupBy({ (repo, line) -> repo to line.kind }, { (_, line) -> line.text })
            .forEach { (key, said) ->
                val (repo, kind) = key
                needsHumanFlagsService.raise(task, kind.reason, detail(said.distinct()), agent, repo = repo, once = true)
            }
        return lines.isNotEmpty()
    }

    private fun detail(said: List<String>): String = said.joinToString("\n") { line -> if (line.last() in ".!?") line else "$line." }
}
