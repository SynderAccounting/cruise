package com.synder.cruise.delivery.external.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.AgentStatus
import com.synder.cruise.delivery.domain.DeliveryAgent
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionMode
import com.synder.cruise.delivery.domain.PhaseGroup
import com.synder.cruise.delivery.domain.isAnalysisPhase
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.settings.service.SettingValidator
import com.synder.cruise.tenancy.TenantSource
import com.synder.cruise.tenancy.repository.OrganizationRepository
import java.util.concurrent.ConcurrentHashMap
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException

private val logger = KotlinLogging.logger {}

/**
 * The single answer to "who runs this phase of this task".
 *
 * Order: the task's own per-phase assignment (`local` included), then the global switch for the phase's family.
 * Two families can be dispatched: analysis phases (`delivery.analyst-executor`, a document comes back) and IMPLEMENT
 * with its review reworks (`delivery.implement-executor`, a pull request comes back). REVIEW is not assignable: a
 * rework follows whoever ran IMPLEMENT ([reviewReworkExecutor]).
 *
 * An unset family setting means `local`, or `external` for an organization whose sessions do not run on this server
 * (`organizations.local_sessions` false).
 */
@Service
class PhaseExecutorPolicyService(
    private val settings: DeliverySettingsResolver,
    private val agentRepository: DeliveryAgentRepository,
    /** Whether the open project's organization runs its sessions on this server, read fresh at every ask. */
    private val localSessions: () -> Boolean = { true },
) : SettingValidator {
    /** The Spring constructor: reads `organizations.local_sessions` of the open project's organization. */
    @Autowired
    constructor(
        settings: DeliverySettingsResolver,
        agentRepository: DeliveryAgentRepository,
        tenants: TenantSource,
        organizations: OrganizationRepository,
    ) : this(settings, agentRepository, {
        // No organization open (the platform's own work), or one that is gone, keeps the default.
        val orgId = tenants.current()?.takeUnless { it.isPlatform }?.orgId
        orgId == null || organizations.findById(orgId).map { it.localSessions }.orElse(true)
    })

    /** The task's own assignment for [phase] (`local` keeps it here whatever the global setting says), else [defaultFor]. */
    fun resolve(
        task: DeliveryTask,
        phase: DeliveryPhase,
    ): ExecutorChoice = resolve(task, phase, ::activeAgents)

    private fun resolve(
        task: DeliveryTask,
        phase: DeliveryPhase,
        agents: () -> List<DeliveryAgent>,
    ): ExecutorChoice {
        task.phaseExecutorsMap()[phase]?.let { return parse(it) }
        return defaultFor(phase, unsetMeans(), agents)
    }

    /**
     * What [phase] runs on when the card does not choose: the family's global setting. A global setting naming an agent
     * that is inactive or does not serve [phase] falls back to any agent, because pinning would leave the work waiting.
     */
    fun defaultFor(phase: DeliveryPhase): ExecutorChoice = defaultFor(phase, unsetMeans(), ::activeAgents)

    private fun unsetMeans(): String = if (localSessions()) "local" else "external"

    private fun defaultFor(
        phase: DeliveryPhase,
        unset: String,
        agents: () -> List<DeliveryAgent>,
    ): ExecutorChoice {
        val globalKey =
            when {
                phase == DeliveryPhase.IMPLEMENT -> DeliverySettingKeys.IMPLEMENT_EXECUTOR
                phase.isAnalysisPhase -> DeliverySettingKeys.ANALYST_EXECUTOR
                else -> return ExecutorChoice.LOCAL
            }
        val global = parse(settings.getString(globalKey, unset))
        val name = global.agentName ?: return global
        val agent = agents().find { it.name == name }
        if (agent != null && phase.name in agent.phasesSet()) return global
        if (warnedGlobalAgents.add("$globalKey=$name/${phase.name}")) {
            logger.warn { "$globalKey names agent \"$name\", which is not active or not enabled for ${phase.name}; any agent may take it" }
        }
        return ExecutorChoice(external = true)
    }

    /** [defaultFor] for each assignable phase, in the form a setting stores. */
    fun defaults(): Map<DeliveryPhase, String> {
        val unset = unsetMeans()
        return DISPATCHABLE.associateWith { defaultFor(it, unset, ::activeAgents).stored() }
    }

    override fun validate(
        key: String,
        value: String,
    ): String = validateGlobal(key, value)

    /**
     * Validates and normalises a global executor setting: `local`, `external`, or `external:<agent>` with an active
     * agent enabled for every phase of the family, since the family moves together. Other keys pass through.
     */
    fun validateGlobal(
        key: String,
        value: String,
    ): String {
        val phases = GLOBAL_SETTING_PHASES[key] ?: return value
        val choice =
            parseStrict(value)
                ?: throw ResponseStatusException(
                    HttpStatus.UNPROCESSABLE_CONTENT,
                    "unknown executor \"${value.trim()}\" for $key — use local, external or external:<agent>",
                )
        val name = choice.agentName ?: return if (choice.external) "external" else "local"
        val agent =
            activeAgents().find { it.name == name }
                ?: throw ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "no active agent named \"$name\"")
        val missing = phases.filter { it.name !in agent.phasesSet() }
        if (missing.isNotEmpty()) {
            throw ResponseStatusException(
                HttpStatus.UNPROCESSABLE_CONTENT,
                "agent \"$name\" is not enabled for ${missing.joinToString(", ") { it.name }}",
            )
        }
        return "external:$name"
    }

    /**
     * Who takes the fixes for review comments on [task]'s pull requests: whoever ran its IMPLEMENT ([ranImplement],
     * the agent that actually claimed the run, which can differ from the assignment). It still has the branch,
     * dependencies and its account on the pull request.
     *
     * A named agent that is disabled, gone or not enabled for REVIEW takes nothing and the rework goes local: a work
     * order pinned to it would never be claimed and its lease is only granted on a claim, so it would sit forever.
     * With nobody named, the rework is queued for any agent serving REVIEW.
     */
    fun reviewReworkExecutor(
        task: DeliveryTask,
        ranImplement: String?,
    ): ExecutorChoice = reviewReworkExecutor(task, ranImplement, ::activeAgents)

    /** [reviewReworkExecutor], with the project's active agents read through [agents]: a list of cards passes one read for all its tasks. */
    fun reviewReworkExecutor(
        task: DeliveryTask,
        ranImplement: String?,
        agents: () -> List<DeliveryAgent>,
    ): ExecutorChoice {
        val assigned = resolve(task, DeliveryPhase.IMPLEMENT, agents)
        val named = ranImplement ?: assigned.agentName
        if (named != null) {
            val agent = agents().find { it.name == named }
            val servesReview = agent != null && DeliveryPhase.REVIEW.name in agent.phasesSet()
            return if (servesReview) ExecutorChoice(external = true, agentName = named) else ExecutorChoice.LOCAL
        }
        return if (assigned.external) ExecutorChoice(external = true) else ExecutorChoice.LOCAL
    }

    /**
     * Who takes a rework of [phase]: the previous attempt's claimer when [mode] amends or restarts work it owns (its
     * clone, its account on the pull request) and it is still active and serves the phase. Otherwise [assignment]'s
     * agent (null: any). An analysis start-over owns nothing on GitHub, so it follows the assignment.
     */
    fun reworkAgent(
        phase: DeliveryPhase,
        mode: ExecutionMode,
        assignment: ExecutorChoice,
        previousClaimer: String?,
    ): String? {
        val owned = mode == ExecutionMode.REQUEST_CHANGES || (mode == ExecutionMode.FULL_REWORK && phase == DeliveryPhase.IMPLEMENT)
        if (owned && previousClaimer != null) {
            val agent = activeAgents().find { it.name == previousClaimer }
            if (agent != null && phase.name in agent.phasesSet()) return previousClaimer
        }
        return assignment.agentName
    }

    /** Phases a manager may hand to an agent: what dispatch supports, narrowed to what agents serve. */
    fun assignablePhases(): List<DeliveryPhase> {
        val served = activeAgents().flatMap { it.phasesSet() }.toSet()
        return DISPATCHABLE.filter { it.name in served }
    }

    /**
     * Validates and normalises an assignment before storing it; null when it assigns nothing. Refuses a phase that
     * cannot be dispatched, a non-executor value, and an unknown, disabled or not-enabled agent, which would become
     * an execution nobody may claim. `local` is an assignment of its own: it keeps the phase here whatever the
     * global setting says. Any active agent serving the phase may be named, whoever owns it.
     */
    fun validate(assignment: Map<DeliveryPhase, String>): String? {
        val agents = activeAgents().associateBy { it.name }
        val stored =
            assignment.mapValues { (phase, raw) ->
                if (phase !in DISPATCHABLE) {
                    throw ResponseStatusException(
                        HttpStatus.UNPROCESSABLE_CONTENT,
                        "${phase.name} cannot be run externally — only ${DISPATCHABLE.joinToString(", ") { it.name }} can",
                    )
                }
                val choice =
                    parseStrict(raw)
                        ?: throw ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "unknown executor \"$raw\" for ${phase.name}")
                choice.agentName?.let { name ->
                    val agent =
                        agents[name]
                            ?: throw ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "no active agent named \"$name\"")
                    if (phase.name !in agent.phasesSet()) {
                        throw ResponseStatusException(
                            HttpStatus.UNPROCESSABLE_CONTENT,
                            "agent \"$name\" is not enabled for ${phase.name}",
                        )
                    }
                }
                choice.stored()
            }
        // CSV to match the task's other phase columns; null when empty.
        return stored.entries
            .sortedBy { DeliveryPhase.entries.indexOf(it.key) }
            .joinToString(",") { "${it.key.name}=${it.value}" }
            .ifEmpty { null }
    }

    private fun parse(raw: String?): ExecutorChoice = parseStrict(raw) ?: ExecutorChoice.LOCAL

    private fun parseStrict(raw: String?): ExecutorChoice? {
        val value = raw?.trim() ?: return null
        return when {
            value.equals("local", ignoreCase = true) -> ExecutorChoice.LOCAL
            value.equals("external", ignoreCase = true) -> ExecutorChoice(external = true)
            value.startsWith("external:", ignoreCase = true) ->
                ExecutorChoice(external = true, agentName = value.substringAfter(':').trim().ifEmpty { null })
            else -> null
        }
    }

    /** The project's active agents, read afresh at every call. */
    fun activeAgents(): List<DeliveryAgent> = agentRepository.findAll().filter { it.status == AgentStatus.ACTIVE }

    /** Reported once, not on every pass of the review monitor. */
    private val warnedGlobalAgents = ConcurrentHashMap.newKeySet<String>()

    companion object {
        /** Phases external dispatch can build a work order for, in pipeline order. REVIEW is absent: it follows IMPLEMENT's agent. */
        val DISPATCHABLE = PhaseGroup.ANALYSIS.phases + DeliveryPhase.IMPLEMENT

        /**
         * Why [value] of [key] cannot be an organization's default: there a global executor setting is `local` or
         * `external` alone, since an agent serves one project. Null when it can be, or [key] is no executor setting.
         */
        fun organizationDefaultProblem(
            key: String,
            value: String,
        ): String? {
            val named =
                value
                    .trim()
                    .takeIf { it.startsWith("external:", ignoreCase = true) }
                    ?.substringAfter(':')
                    ?.trim()
            if (key !in GLOBAL_SETTING_PHASES || named.isNullOrEmpty()) return null
            return "$key for every project of the organization is local or external: an agent serves one project, so name it in that " +
                "project's settings"
        }

        private val GLOBAL_SETTING_PHASES =
            mapOf(
                DeliverySettingKeys.IMPLEMENT_EXECUTOR to listOf(DeliveryPhase.IMPLEMENT),
                DeliverySettingKeys.ANALYST_EXECUTOR to PhaseGroup.ANALYSIS.phases,
            )
    }
}
