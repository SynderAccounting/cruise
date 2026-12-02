package com.synder.cruise.delivery.external.service

import com.synder.cruise.delivery.domain.DeliveryAgent
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ReportedSkills
import com.synder.cruise.delivery.domain.SkippedSkills
import com.synder.cruise.delivery.dto.AgentSkillsInfo
import com.synder.cruise.delivery.dto.AgentSkillsReport
import com.synder.cruise.delivery.dto.MissingSkills
import com.synder.cruise.delivery.engine.EngineId
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.service.TaskSkillChoice
import com.synder.cruise.skills.domain.MappedSkill
import com.synder.cruise.skills.service.ProjectMappedSkills
import com.synder.cruise.skills.service.SkillPhases
import java.time.Instant
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * An external agent's skills: what it says it has, on a claim or a heartbeat ([AgentSkillsReport]), kept on its row
 * ([ReportedSkills]); and what it has of the skills its project gives the phases it serves — on the task's log when it
 * claims a phase that runs with skills, and on Settings → Agents. A skill it lacks never blocks a claim or a run: the
 * phase runs without it on that agent.
 */
@Component
class AgentSkills(
    private val deliveryAgentRepository: DeliveryAgentRepository,
    private val projectMappedSkills: ProjectMappedSkills,
) {
    /**
     * Keeps [report] on agent [name] when it says anything — its skills, its engine, or both — and answers what is kept now;
     * null when it says nothing. Each field it carries replaces what was kept of it, one it leaves out keeps its value, and
     * an engine id the portal does not know is not kept.
     */
    fun record(
        name: String?,
        report: AgentSkillsReport?,
    ): ReportedSkills? {
        if (report == null || (report.skills == null && report.engine == null)) return null
        val agent = name?.let { deliveryAgentRepository.findByName(it) } ?: return null
        val before = ReportedSkills.of(agent)
        val kept =
            ReportedSkills(
                names = report.skills?.let(ReportedSkills::kept) ?: before?.names.orEmpty(),
                engine = report.engine?.let { engineOf(name, it) } ?: before?.engine,
                at = Instant.now(),
            )
        deliveryAgentRepository.recordSkills(requireNotNull(agent.id), kept.names.joinToString("\n"), kept.engine, kept.at)
        return kept
    }

    /** The engine id agent [name] [said] it runs on; null, logged, for one the portal does not know. */
    private fun engineOf(
        name: String,
        said: String,
    ): String? {
        val engine = EngineId.of(said.trim().lowercase())
        if (engine == null) {
            // What an agent sends is repeated with no control character: a line break in it would write a log line of its own.
            val echoed = said.filterNot(Char::isISOControl).take(MAX_ECHO)
            logger.warn { "Agent $name said it runs on \"$echoed\", which is no engine id: not kept" }
        }
        return engine?.id
    }

    /**
     * The task-log line of agent [name]'s claim of [task]'s phase — [reported], what the claim said, else what it said before
     * — when the phase runs with skills and uses some; null otherwise.
     */
    fun claimLine(
        task: DeliveryTask,
        name: String?,
        reported: ReportedSkills?,
    ): String? {
        if (!task.runsWithSkills(task.phase)) return null
        val given = projectMappedSkills.usableByPhase()[task.phase].orEmpty()
        val used = TaskSkillChoice.kept(given, SkippedSkills.inPhase(task.skippedSkills, task.phase)).map { it.name }
        if (used.isEmpty()) return null
        val report =
            reported ?: name?.let { deliveryAgentRepository.findByName(it) }?.let(ReportedSkills::of)
                ?: return "--- This agent has not reported its skills ---\n"
        val phase = SkillPhases.titleOf(task.phase)
        val lacks = report.lacks(used)
        val without = if (lacks.size == 1) "it" else "them"
        return when {
            lacks.isNotEmpty() -> "--- This agent lacks ${lacks.joinToString(", ")} for $phase: the phase runs without $without ---\n"
            used.size == 1 -> "--- This agent has the skill $phase uses ---\n"
            else -> "--- This agent has the ${used.size} skills $phase uses ---\n"
        }
    }

    /** The usable skills the open project gives each phase, read once for a list of agents ([info]). */
    fun projectSkills(): Map<DeliveryPhase, List<MappedSkill>> = projectMappedSkills.usableByPhase()

    /** [agent]'s skills against [given], the project's usable skills by phase ([projectSkills]). */
    fun info(
        agent: DeliveryAgent,
        given: Map<DeliveryPhase, List<MappedSkill>>,
    ): AgentSkillsInfo {
        val report = ReportedSkills.of(agent)
        val phases = SkillPhases.SESSION.filter { it.name in agent.phasesSet() }
        val used = phases.flatMap { given[it].orEmpty() }.distinctBy { it.skillId }.size
        val missing =
            report?.let { said ->
                phases.mapNotNull { phase ->
                    val lacks = said.lacks(given[phase].orEmpty().map { skill -> skill.name })
                    if (lacks.isEmpty()) null else MissingSkills(phase, lacks)
                }
            }
        return AgentSkillsInfo(report?.at, report?.engine, used, missing.orEmpty())
    }

    private companion object {
        /** How much of an engine id the portal does not know the log repeats. */
        const val MAX_ECHO = 40
    }
}
