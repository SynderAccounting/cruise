package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.engine.ClaudeCredentials
import com.synder.cruise.delivery.engine.ClaudeCreditPauses
import com.synder.cruise.delivery.engine.EngineChoice
import com.synder.cruise.delivery.engine.EngineSubscriptionPolicy
import com.synder.cruise.delivery.process.AgentRuns
import com.synder.cruise.tenancy.TenantSource
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import org.springframework.stereotype.Component

/**
 * Whether the open project may run work on this server: an agent session, a Chat turn or summary, a document summary,
 * AGENTS.md generation, a repository clone or refresh, and the npm installs they run. An agent session has every
 * permission on our disk, so an organization with `local_sessions = false` (every self-service organization) gets none
 * of it and its phases go to its own agents. The one exception is a document summary, a Claude run with no tool at all
 * ([toolFreeClaudeRefusal]).
 *
 * Also refused: an archived project (its session would hold a slot nobody watches), an organization that is not ACTIVE,
 * a Claude run without the credential its method needs ([ClaudeCredentials.missing]), and a Claude run whose credential
 * is paused (credit ran out, or the API key was refused or rate limited) until resumed, replaced or the pause ends
 * ([ClaudeCreditPauses]).
 *
 * Read fresh at every start, never cached, so an archive, resume or platform switch counts at the next start. Every
 * organization is held to the same rules.
 *
 * An agent CLI is asked once more ([agentRefusal]): while the session sandbox is on and cannot run on this server, none
 * starts ([AgentRuns.refusal]). A clone, a refresh and their npm installs run no agent and are not.
 */
@Component
class LocalSessionPolicy(
    private val tenants: TenantSource,
    private val projects: ProjectRepository,
    private val organizations: OrganizationRepository,
    private val credentials: ClaudeCredentials,
    private val pauses: ClaudeCreditPauses,
    /** Whether an agent CLI may start on this server at all: the session sandbox, when it is on. */
    private val runs: AgentRuns = AgentRuns.UNCONFINED,
    /** Whether the open project's organization may run Codex and Gemini by subscription; none: every one may. */
    private val engineSubscriptions: EngineSubscriptionPolicy? = null,
) {
    /**
     * Why a session of [choice] may not run for the open project although the gate lets it: Codex or Gemini by
     * subscription (a login kept on this server) in an organization the platform does not allow it
     * ([EngineSubscriptionPolicy]). Null when it may. Asked beside [agentRefusal].
     */
    fun engineRefusal(choice: EngineChoice): String? {
        val policy = engineSubscriptions ?: return null
        val orgId = tenants.current()?.takeUnless { it.isPlatform }?.orgId
        return policy.refusal(choice.engine, choice.authMethod, orgId)
    }

    /** Why the open project may not run local work now ([claude]: work that runs the Claude CLI), or null when it may. */
    fun refusal(claude: Boolean): String? = refusal(claude, toolFree = false)

    /** [refusal] plus the session sandbox's, for work that runs an agent CLI. */
    fun agentRefusal(claude: Boolean): String? = refusal(claude) ?: runs.refusal()

    /** Throws [LocalSessionRefused] with [agentRefusal]'s sentence when there is one. */
    fun checkAgent(claude: Boolean) {
        agentRefusal(claude)?.let { throw LocalSessionRefused(it) }
    }

    /**
     * [refusal] for the one Claude run that needs no sandbox: a document's Summary
     * ([com.synder.cruise.delivery.docs.PhaseDocumentSummarizer]), `claude -p` with no tool, MCP server or saved
     * session, in an empty directory, over the document's text alone. It touches nothing on our disk, so an organization
     * whose sessions do not run here gets it too. Everything else holds as for any Claude run, plus the sandbox.
     */
    fun toolFreeClaudeRefusal(): String? = refusal(claude = true, toolFree = true) ?: runs.refusal()

    /** Throws [LocalSessionRefused] with [toolFreeClaudeRefusal]'s sentence when there is one. */
    fun checkToolFreeClaude() {
        toolFreeClaudeRefusal()?.let { throw LocalSessionRefused(it) }
    }

    private fun refusal(
        claude: Boolean,
        toolFree: Boolean,
    ): String? {
        val tenant =
            tenants.current()?.takeUnless { it.isPlatform }?.takeIf { it.projectId != null }
                ?: return "No project is open: work on this server belongs to a project"
        val project = projects.findById(tenant.projectId!!).orElse(null) ?: return "Project ${tenant.projectId} does not exist"
        if (project.archivedAt != null) return "${project.name} is archived: none of its work runs on this server"
        val organization = organizations.findById(tenant.orgId).orElse(null) ?: return "Organization ${tenant.orgId} does not exist"
        if (organization.status != OrganizationStatus.ACTIVE) {
            return "${organization.name} is ${organization.status.name.lowercase()}: none of its work runs on this server"
        }
        if (!organization.localSessions && !toolFree) {
            return "Sessions of ${organization.name} do not run on this server — give the phase to your own agent (Settings → Agents)"
        }
        if (claude) credentials.missing(tenant)?.let { return it }
        if (claude) pauses.openFor(tenant)?.let { return ClaudeCreditPauses.sentence(project.name, it) }
        return null
    }

    /** Throws [LocalSessionRefused] with [refusal]'s sentence when there is one. */
    fun check(claude: Boolean) {
        refusal(claude)?.let { throw LocalSessionRefused(it) }
    }
}
