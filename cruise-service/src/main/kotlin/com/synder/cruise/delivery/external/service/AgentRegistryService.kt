package com.synder.cruise.delivery.external.service

import com.synder.cruise.delivery.domain.AgentStatus
import com.synder.cruise.delivery.domain.DeliveryAgent
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.dto.AgentCreatedResponse
import com.synder.cruise.delivery.dto.AgentInfo
import com.synder.cruise.delivery.dto.AgentPermissions
import com.synder.cruise.delivery.dto.AgentSkillsInfo
import com.synder.cruise.delivery.dto.CreateAgentRequest
import com.synder.cruise.delivery.dto.UpdateAgentRequest
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.service.QaFeature
import com.synder.cruise.delivery.service.QaNotAvailable
import com.synder.cruise.security.Caller
import com.synder.cruise.skills.domain.MappedSkill
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException

@Service
class AgentRegistryService(
    private val agentRepository: DeliveryAgentRepository,
    /** Whether the organization has QA ([QaFeature]); null only in tests that build this by hand, which have QA. */
    private val qa: QaFeature? = null,
    /** What each agent says it has against the skills the project gives its phases; null only in tests, which show none. */
    private val agentSkills: AgentSkills? = null,
) {
    companion object {
        fun generateToken(): String {
            val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }

        fun sha256(value: String): String =
            MessageDigest
                .getInstance("SHA-256")
                .digest(value.toByteArray())
                .joinToString("") { "%02x".format(it) }
    }

    /** Everyone who can open the tab sees every agent: knowing a machine exists is not a permission. */
    fun list(): List<AgentInfo> {
        val given = agentSkills?.projectSkills().orEmpty()
        return agentRepository.findAll().sortedBy { it.name }.map { it.toInfo(given) }
    }

    /** What the caller may do here, so the UI states one set of rules rather than reimplementing them. */
    fun permissions(): AgentPermissions =
        AgentPermissions(
            isAdmin = Caller.isManager(),
            myEmail = Caller.email(),
            allowedPhases = allowedPhasesForCaller().toList().sorted(),
        )

    fun create(request: CreateAgentRequest): AgentCreatedResponse {
        validatePhases(request.phases)
        requireQaFor(request.phases)
        requirePhasesWithinCallersReach(request.phases)
        if (agentRepository.existsByName(request.name.trim())) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "an agent named '${request.name}' already exists")
        }
        val token = generateToken()
        val saved =
            agentRepository.save(
                DeliveryAgent(
                    name = request.name.trim(),
                    ownerEmail = ownerFor(request.ownerEmail),
                    phases = request.phases.joinToString(","),
                    tokenHash = sha256(token),
                ),
            )
        return AgentCreatedResponse(saved.toInfo(), token)
    }

    fun regenerate(id: UUID): AgentCreatedResponse {
        val agent = find(id)
        requireCanManage(agent)
        val token = generateToken()
        agent.tokenHash = sha256(token)
        return AgentCreatedResponse(agentRepository.save(agent).toInfo(), token)
    }

    fun update(
        id: UUID,
        request: UpdateAgentRequest,
    ): AgentInfo {
        val agent = find(id)
        requireCanManage(agent)
        request.ownerEmail?.let {
            // Handing an agent to somebody else is a manager's call. An owner editing their own would
            // otherwise be able to give it away — and then no longer be able to take it back.
            if (!Caller.isManager() && !Caller.isSelf(it)) {
                throw ResponseStatusException(HttpStatus.FORBIDDEN, "only a manager can change who an agent belongs to")
            }
            agent.ownerEmail = it.trim()
        }
        request.phases?.let {
            validatePhases(it)
            requireQaFor(it)
            requirePhasesWithinCallersReach(it)
            agent.phases = it.joinToString(",")
        }
        request.status?.let { agent.status = AgentStatus.valueOf(it) }
        return agentRepository.save(agent).toInfo()
    }

    private fun find(id: UUID): DeliveryAgent =
        agentRepository.findById(id).orElseThrow {
            ResponseStatusException(HttpStatus.NOT_FOUND, "unknown agent")
        }

    private fun validatePhases(phases: List<String>) {
        if (phases.isEmpty() || phases.any { it !in AgentPhaseReach.ALLOWED_PHASES }) {
            throw ResponseStatusException(
                HttpStatus.UNPROCESSABLE_CONTENT,
                "phases must be a non-empty subset of ${AgentPhaseReach.ALLOWED_PHASES}",
            )
        }
    }

    /** An agent of the QA family — one serving a QA phase — needs a project with QA ([QaNotAvailable], a 409 that says which switch is off). */
    private fun requireQaFor(phases: List<String>) {
        if (phases.none { it in AgentPhaseReach.QA_PHASES } || hasQa()) return
        qa?.require()
        throw QaNotAvailable()
    }

    private fun hasQa(): Boolean = qa?.enabled() != false

    /** Every phase the caller's roles put together allow ([AgentPhaseReach]). */
    private fun allowedPhasesForCaller(): Set<String> = AgentPhaseReach.ofCaller(hasQa())

    private fun requirePhasesWithinCallersReach(phases: List<String>) {
        val allowed = allowedPhasesForCaller()
        val refused = phases.filter { it !in allowed }
        if (refused.isNotEmpty()) {
            throw ResponseStatusException(
                HttpStatus.FORBIDDEN,
                if (allowed.isEmpty()) {
                    "your roles do not let you register an agent for any phase"
                } else {
                    "your roles cover ${allowed.sorted()}, not ${refused.sorted()}"
                },
            )
        }
    }

    /**
     * Editing, disabling and re-tokening belong to the agent's owner and to a manager. Everyone else can
     * see the row and nothing more — an agent is somebody's machine, and its token is the key to it.
     */
    private fun requireCanManage(agent: DeliveryAgent) {
        if (!Caller.isManager() && !Caller.isSelf(agent.ownerEmail)) {
            throw ResponseStatusException(
                HttpStatus.FORBIDDEN,
                "\"${agent.name}\" belongs to ${agent.ownerEmail} — only its owner or a manager can change it",
            )
        }
    }

    /** A manager may name anyone; everyone else gets themselves, whatever the request said. */
    private fun ownerFor(requested: String): String {
        val caller = Caller.email()
        if (!Caller.isManager()) {
            return caller ?: throw ResponseStatusException(HttpStatus.FORBIDDEN, "an agent needs an owner")
        }
        return requested.trim().ifEmpty { caller.orEmpty() }
    }

    /** The agent as the tab lists it, its skills against [given] — the project's usable skills by phase, read once per answer. */
    private fun DeliveryAgent.toInfo(given: Map<DeliveryPhase, List<MappedSkill>> = agentSkills?.projectSkills().orEmpty()): AgentInfo {
        val skills = agentSkills?.info(this, given) ?: AgentSkillsInfo(null, null, 0, emptyList())
        return AgentInfo(checkNotNull(id), name, ownerEmail, phasesSet().toList().sorted(), status.name, lastSeenAt, createdAt, skills)
    }
}
