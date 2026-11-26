package com.synder.cruise.delivery.snapshot

import com.synder.cruise.delivery.engine.ClaudeEngine
import com.synder.cruise.delivery.engine.EngineChoice
import com.synder.cruise.delivery.engine.EngineSelector
import com.synder.cruise.delivery.service.LocalSessionPolicy
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.UUID
import org.springframework.stereotype.Component

/**
 * What a refusal of a task's session adds when the engine the task keeps is not the one its project runs the phase
 * on now: the kept engine may be the very reason it is refused — a credential the project no longer keeps, an engine the
 * platform stopped allowing — and the way out is the task's own Settings tab ("Use {Project}'s settings"). Said only where
 * switching helps: when the project's own engine may run now. An organization that runs no local sessions, an archived
 * project, a sandbox that cannot start refuse the project's engine too, and pointing at the button would mislead.
 */
@Component
class KeptEngineNote(
    private val engines: EngineSelector,
    private val kept: KeptSettings,
    private val projects: ProjectRepository,
    private val localSessions: LocalSessionPolicy,
) {
    /**
     * The sentence for task [taskId]'s [phaseKey] — [readOnly]: a read-only session, held to reading where [confinable] —
     * when the engine and model the task keeps differ from its project's now: "This task keeps {engine · model} from its
     * settings v{N}; {Project} runs {phase} on {engine · model} now — use {Project}'s settings on the task's Settings tab to
     * switch." Null when they are the same, when the project's own engine would be refused as well, and for a task with no
     * snapshot.
     */
    fun of(
        taskId: UUID,
        phaseKey: String,
        readOnly: Boolean = false,
        confinable: Boolean = false,
    ): String? {
        val snapshot = kept.current(taskId) ?: return null
        val keptChoice = if (readOnly) engines.resolveReadOnly(taskId, phaseKey, confinable) else engines.resolve(taskId, phaseKey)
        val live = if (readOnly) engines.resolveReadOnlyLive(phaseKey, confinable) else engines.resolveLive(phaseKey)
        if (keptChoice.engine.id == live.engine.id && keptChoice.model == live.model) return null
        // Only where switching helps: the project's own engine has to be one that may run now.
        val liveRefused = localSessions.agentRefusal(claude = live.engine.id == ClaudeEngine.ID) ?: localSessions.engineRefusal(live)
        if (liveRefused != null) return null
        val project = snapshot.projectId?.let { projects.findById(it).orElse(null)?.name } ?: "The project"
        return "This task keeps ${label(keptChoice)} from its settings v${snapshot.version}; $project runs ${phaseName(phaseKey)} on " +
            "${label(live)} now — use $project's settings on the task's Settings tab to switch."
    }

    /** "Claude · opus"; the engine alone on its own default model. */
    private fun label(choice: EngineChoice): String = listOfNotNull(choice.engine.displayName, choice.model).joinToString(" · ")

    /** "Implement" for IMPLEMENT; "bug fixes" for a QA bug fix's sessions. */
    private fun phaseName(phaseKey: String): String =
        if (phaseKey == BUG_FIX) "bug fixes" else phaseKey.lowercase().replaceFirstChar { it.uppercase() }

    private companion object {
        /** The engine key of a QA bug fix's sessions. */
        const val BUG_FIX = "BugFix"
    }
}
