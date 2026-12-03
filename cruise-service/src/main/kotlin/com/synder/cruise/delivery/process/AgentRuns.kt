package com.synder.cruise.delivery.process

import com.synder.cruise.delivery.service.LocalSessionRefused
import com.synder.cruise.skills.domain.RunSkills

/**
 * How the portal starts an agent CLI for the open project — a phase's or a side session
 * ([com.synder.cruise.delivery.service.AgentSessionManager]), a Chat turn or summary, AGENTS.md generation, a
 * document summary. Each of the five launchers builds its process as before
 * ([com.synder.cruise.shared.process.ChildProcesses]), then [open]s a run on its environment — the project's home,
 * caches and temporary directory ([ProjectHome]) — adds its own credentials, and starts what the run's [AgentRun.command]
 * answers: the command in the session sandbox while `delivery.session-sandbox` is on ([SessionSandbox]).
 * [AgentRun.close] once the process is over.
 */
interface AgentRuns {
    /** Why no agent CLI may start on this server now — the sandbox is on and cannot run here; null when one may. */
    fun refusal(): String?

    /** Whether runs go into the session sandbox now (`delivery.session-sandbox` is on). */
    fun sandboxed(): Boolean

    /**
     * Opens a run for the open project: its home and caches put into [environment], a temporary directory of its own made.
     * Throws [com.synder.cruise.delivery.service.LocalSessionRefused] with [refusal]'s sentence when there is one, and
     * [IllegalStateException] when the run's directories cannot be made — nothing is left behind either way.
     */
    fun open(environment: MutableMap<String, String>): AgentRun

    /**
     * [open] for a run whose prompt was written with [skills], the project's mapping as read for it: the run's skill links and
     * sandbox are made from the same reading ([RunSkillsOpener]). Null: they are read when the run opens.
     */
    fun open(
        environment: MutableMap<String, String>,
        skills: RunSkills?,
    ): AgentRun = open(environment)

    /**
     * Why a run that must go into the sandbox whatever `delivery.session-sandbox` says cannot start on this server — bwrap
     * cannot run here — or null when it can. Such a run is one the sandbox holds to reading ([SandboxLayout.readOnlyProject]): the
     * switch decides whether every session is confined, not whether the server is able to confine one. Runs that say nothing of
     * it cannot be confined: the answer is closed unless an implementation opens it.
     */
    fun confinedRefusal(): String? = "the session sandbox cannot run here"

    /**
     * [open] for a run that goes into the sandbox whether or not the switch is on. Throws
     * [com.synder.cruise.delivery.service.LocalSessionRefused] with [confinedRefusal]'s sentence when there is one.
     */
    fun openConfined(environment: MutableMap<String, String>): AgentRun =
        throw LocalSessionRefused(confinedRefusal() ?: "This run needs the session sandbox, and was given none")

    /** [openConfined] for a run whose prompt was written with [skills], as [open] with them. */
    fun openConfined(
        environment: MutableMap<String, String>,
        skills: RunSkills?,
    ): AgentRun = openConfined(environment)

    companion object {
        /** Runs with the server's HOME and no temporary directory of their own. Tests use it. */
        val UNCONFINED: AgentRuns =
            object : AgentRuns {
                override fun refusal(): String? = null

                override fun sandboxed(): Boolean = false

                override fun open(environment: MutableMap<String, String>): AgentRun = AgentRun(temp = null, root = null)
            }
    }
}
